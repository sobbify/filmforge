// Port of client/src/lib/exportAdjust.ts.
#include <algorithm>
#include <cmath>
#include "engine.h"
#include "parallel.h"

namespace film {
namespace {
constexpr double LUMA[3] = {0.2126, 0.7152, 0.0722};
constexpr int STEPS = 16384;
constexpr double MAX_GAIN = 8;

struct Tables {
  std::array<float, 256> toLinear;
  std::vector<uint8_t> toSrgb;
  Tables() : toSrgb(STEPS + 1) {
    for (int v = 0; v < 256; v++) {
      const double c = v / 255.0;
      toLinear[v] = float(c <= 0.04045 ? c / 12.92 : std::pow((c + 0.055) / 1.055, 2.4));
    }
    for (int i = 0; i <= STEPS; i++) {
      const double c = double(i) / STEPS;
      toSrgb[i] = uint8_t(std::floor(255 * (c <= 0.0031308 ? c * 12.92 : 1.055 * std::pow(c, 1 / 2.4) - 0.055) + 0.5));
    }
  }
};
const Tables &tables() { static const Tables t; return t; }

double luminance(double r, double g, double b) { return r * LUMA[0] + g * LUMA[1] + b * LUMA[2]; }
int step(double v) { return int(std::floor(std::max(0.0, std::min(1.0, v)) * STEPS + 0.5)); }

Triple neutralise(const FilmCurves &curves, double r, double g, double b) {
  const double y = luminance(r, g, b);
  const int i = int(std::floor(std::min(1.0, y) * STEPS + 0.5));
  auto fix = [&](double v, double gain) {
    const double out = gain > 1 && v * gain > y ? v + y * (1 - 1 / gain) : v * gain;
    return std::min(1.0, out);
  };
  return {fix(r, curves.gain[0][i]), fix(g, curves.gain[1][i]), fix(b, curves.gain[2][i])};
}

Triple chroma(const Triple &v) {
  const double mean = std::cbrt(v[0] * v[1] * v[2]);
  return {v[0] / mean, v[1] / mean, v[2] / mean};
}

struct Estimate { bool hasWhite; Triple white; };

Estimate estimateLight(const Image &image) {
  const double scale = std::min(1.0, 384.0 / std::max(image.width, image.height));
  const int width = std::max(1, int(std::floor(image.width * scale + 0.5)));
  const int height = std::max(1, int(std::floor(image.height * scale + 0.5)));
  std::vector<double> sum(size_t(width) * height * 3);
  std::vector<uint32_t> count(size_t(width) * height);
  const auto &toLinear = tables().toLinear;
  for (int y = 0; y < image.height; y++) {
    const int row = std::min(height - 1, int(int64_t(y) * height / image.height));
    for (int x = 0; x < image.width; x++) {
      const size_t p = size_t(row) * width + std::min(width - 1, int(int64_t(x) * width / image.width));
      const size_t i = (size_t(y) * image.width + x) * 4;
      for (int c = 0; c < 3; c++) sum[p * 3 + c] += toLinear[image.data[i + c]];
      count[p]++;
    }
  }
  std::vector<float> rgb(sum.size());
  for (size_t i = 0; i < sum.size(); i++) rgb[i] = float(sum[i] / count[i / 3]);

  auto peak = [&](size_t p) { return std::max({rgb[p * 3], rgb[p * 3 + 1], rgb[p * 3 + 2]}); };
  auto usable = [&](size_t p) { const float m = peak(p); return m > 0.01 && m < 0.95; };
  Triple shades{0, 0, 0}, edges{0, 0, 0};
  int used = 0, coloured = 0;
  for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
    const size_t p = size_t(y) * width + x;
    if (!usable(p)) continue;
    used++;
    const double r = rgb[p * 3], g = rgb[p * 3 + 1], b = rgb[p * 3 + 2];
    if (std::max({r, g, b}) - std::min({r, g, b}) > 0.04 * std::max({r, g, b})) coloured++;
    for (int c = 0; c < 3; c++) {
      shades[c] += std::pow(double(rgb[p * 3 + c]), 6);
      if (x + 1 < width && y + 1 < height && usable(p + 1) && usable(p + width))
        edges[c] += std::pow(std::hypot(double(rgb[(p + 1) * 3 + c]) - rgb[p * 3 + c],
                                        double(rgb[(p + width) * 3 + c]) - rgb[p * 3 + c]), 6);
    }
  }
  if (used < 16 || coloured < used * 0.01) return {false, {1, 1, 1}};

  auto root = [](const Triple &v) {
    Triple out{};
    for (int c = 0; c < 3; c++) out[c] = std::pow(std::max(v[c], 1e-30), 1.0 / 6);
    return chroma(out);
  };
  std::vector<std::pair<Triple, double>> cues{{root(shades), 1.0}};
  if (edges[0] > 0 && edges[1] > 0 && edges[2] > 0) cues.push_back({root(edges), 1.0});

  Triple near = cues[0].first;
  double share = 0;
  for (double limit : {0.45, 0.35, 0.27, 0.2, 0.16}) {
    Triple total{0, 0, 0};
    double weight = 0;
    int hits = 0;
    for (size_t p = 0; p < size_t(width) * height; p++) {
      if (!usable(p)) continue;
      const double r = rgb[p * 3] / near[0], g = rgb[p * 3 + 1] / near[1], b = rgb[p * 3 + 2] / near[2];
      const double spread = (std::max({r, g, b}) - std::min({r, g, b})) / std::max({r, g, b});
      if (spread >= limit) continue;
      const double w = (1 - spread / limit) * std::sqrt(double(peak(p)));
      for (int c = 0; c < 3; c++) total[c] += rgb[p * 3 + c] * w;
      weight += w;
      hits++;
    }
    if (hits < used * 0.005) break;
    near = chroma({total[0] / weight, total[1] / weight, total[2] / weight});
    share = double(hits) / used;
  }
  if (share > 0) cues.push_back({near, 1 + 3 * std::min(1.0, share / 0.2)});

  double weights = 0;
  for (const auto &cue : cues) weights += cue.second;
  Triple logs{0, 0, 0};
  for (int c = 0; c < 3; c++) {
    for (const auto &cue : cues) logs[c] += cue.second * std::log(cue.first[c]);
    logs[c] /= weights;
  }
  double spread = 0;
  for (const auto &cue : cues) {
    double d = 0;
    for (int c = 0; c < 3; c++) d += std::pow(std::log(cue.first[c]) - logs[c], 2);
    spread += cue.second * d;
  }
  const double disagreement = std::sqrt(spread / weights);
  const double strength = std::max(0.35, std::min(0.95, 1.05 - disagreement * 1.6));
  const double limit = std::log(1.8);
  Triple white{};
  for (int c = 0; c < 3; c++) white[c] = std::exp(std::max(-limit, std::min(limit, logs[c] * strength)));
  return {true, chroma(white)};
}

using Matrix = std::array<Triple, 3>;
Matrix multiply(const Matrix &a, const Matrix &b) {
  Matrix out{};
  for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++)
    for (int k = 0; k < 3; k++) out[r][c] += a[r][k] * b[k][c];
  return out;
}
Triple apply(const Matrix &m, const Triple &v) {
  Triple out{};
  for (int r = 0; r < 3; r++) for (int k = 0; k < 3; k++) out[r] += m[r][k] * v[k];
  return out;
}

Matrix adaptation(const Triple &white) {
  const Matrix toXyz{{{0.4124564, 0.3575761, 0.1804375}, {0.2126729, 0.7151522, 0.072175}, {0.0193339, 0.119192, 0.9503041}}};
  const Matrix toRgb{{{3.2404542, -1.5371385, -0.4985314}, {-0.969266, 1.8760108, 0.041556}, {0.0556434, -0.2040259, 1.0572252}}};
  const Matrix bradford{{{0.8951, 0.2664, -0.1614}, {-0.7502, 1.7135, 0.0367}, {0.0389, -0.0685, 1.0296}}};
  const Matrix inverse{{{0.9869929, -0.1470543, 0.1599627}, {0.4323053, 0.5183603, 0.0492912}, {-0.0085287, 0.0400428, 0.9684867}}};
  const Matrix toCone = multiply(bradford, toXyz);
  const Triple from = apply(toCone, white), to = apply(toCone, {1, 1, 1});
  Matrix gains{};
  for (int i = 0; i < 3; i++) gains[i][i] = to[i] / from[i];
  Matrix m = multiply(toRgb, multiply(inverse, multiply(gains, toCone)));
  double grey = 0;
  for (int r = 0; r < 3; r++) grey += LUMA[r] * (m[r][0] + m[r][1] + m[r][2]);
  for (auto &row : m) for (auto &v : row) v /= grey;
  return m;
}

double smooth(double x) { const double t = std::max(0.0, std::min(1.0, x)); return t * t * (3 - 2 * t); }
}  // namespace

FilmCurves filmCurves(const Stock &stock, Controls controls) {
  FilmCurves curves;
  if (stock.process == Process::Bw) return curves;
  controls.autoExposure = false;
  controls.grain = 0;
  controls.lens = 0;
  std::vector<Triple> rendered;
  for (int v = 0; v <= 256; v += 8) {
    const int grey = std::min(v, 255);  // the last patch is pure white
    Image patch(16, 16);
    for (size_t i = 0; i < patch.data.size(); i += 4) {
      patch.data[i] = patch.data[i + 1] = patch.data[i + 2] = uint8_t(grey);
      patch.data[i + 3] = 255;
    }
    const Image out = develop(patch, stock, controls);
    Triple sum{0, 0, 0};
    for (size_t i = 0; i < out.data.size(); i += 4)
      for (int c = 0; c < 3; c++) sum[c] += tables().toLinear[out.data[i + c]] / 256.0;
    rendered.push_back(sum);
  }
  for (int c = 0; c < 3; c++) {
    std::vector<double> xs{0}, ys{1};
    for (const Triple &rgb : rendered) {
      const double luma = luminance(rgb[0], rgb[1], rgb[2]);
      if (luma <= xs.back() + 1e-4 || luma >= 0.999) continue;
      xs.push_back(luma);
      ys.push_back(std::max(1 / MAX_GAIN, std::min(MAX_GAIN, luma / std::max(rgb[c], 1e-6))));
    }
    xs.push_back(1);
    ys.push_back(1);
    size_t k = 0;
    curves.gain[c].resize(STEPS + 1);
    for (int i = 0; i <= STEPS; i++) {
      const double x = double(i) / STEPS;
      while (k + 2 < xs.size() && x > xs[k + 1]) k++;
      curves.gain[c][i] = float(ys[k] + (ys[k + 1] - ys[k]) * (x - xs[k]) / (xs[k + 1] - xs[k]));
    }
  }
  return curves;
}

WhiteBalance autoWhiteBalance(const Image &image, const FilmCurves &curves) {
  WhiteBalance result;
  if (curves.empty()) {
    const Estimate scene = estimateLight(image);
    result.hasWhite = scene.hasWhite;
    result.white = scene.white;
    return result;
  }
  Image uncast(image.width, image.height);
  const auto &t = tables();
  for (size_t i = 0; i < image.data.size(); i += 4) {
    const Triple rgb = neutralise(curves, t.toLinear[image.data[i]], t.toLinear[image.data[i + 1]], t.toLinear[image.data[i + 2]]);
    for (int c = 0; c < 3; c++) uncast.data[i + c] = t.toSrgb[step(rgb[c])];
    uncast.data[i + 3] = image.data[i + 3];
  }
  const Estimate scene = estimateLight(uncast);
  const double limit = std::log(1.25);
  Triple white{};
  for (int c = 0; c < 3; c++) {
    const double v = scene.hasWhite ? scene.white[c] : 1;
    white[c] = std::exp(std::max(-limit, std::min(limit, std::log(v) * 0.5)));
  }
  result.hasWhite = true;
  result.white = chroma(white);
  result.curves = curves;
  return result;
}

void adjust(Image &image, double exposure, double temperature, double tint, const WhiteBalance *automatic) {
  const bool hasAuto = automatic && automatic->hasWhite;
  if (exposure == 0 && temperature == 0 && tint == 0 && !hasAuto) return;
  Triple white{std::pow(2, -temperature / 100 * 0.35), std::pow(2, tint / 100 * 0.25), std::pow(2, temperature / 100 * 0.35)};
  if (hasAuto) for (int c = 0; c < 3; c++) white[c] *= automatic->white[c];
  const FilmCurves *curves = hasAuto && !automatic->curves.empty() ? &automatic->curves : nullptr;
  const double gain = std::pow(2, exposure);
  Matrix m = adaptation(white);
  for (auto &row : m) for (auto &v : row) v *= gain;
  double peak = std::max(1.0, gain);
  for (const auto &row : m) peak = std::max(peak, std::max(0.0, row[0]) + std::max(0.0, row[1]) + std::max(0.0, row[2]));
  const double knee = 0.8;
  const double curve = peak > 1.0001 ? 1 / (1 - knee) - 1 / (peak - knee) : 0;
  const auto &t = tables();
  parallelFor(image.height, [&](int begin, int end) {
    for (size_t i = size_t(begin) * image.width * 4; i < size_t(end) * image.width * 4; i += 4) {
      double r = t.toLinear[image.data[i]], g = t.toLinear[image.data[i + 1]], b = t.toLinear[image.data[i + 2]];
      if (curves) { const Triple n = neutralise(*curves, r, g, b); r = n[0]; g = n[1]; b = n[2]; }
      double nr = m[0][0] * r + m[0][1] * g + m[0][2] * b;
      double ng = m[1][0] * r + m[1][1] * g + m[1][2] * b;
      double nb = m[2][0] * r + m[2][1] * g + m[2][2] * b;
      const double top = std::max({r, g, b}), floor = std::min({r, g, b});
      if (top > 0.82 && floor > 0.2) {
        const double keep = smooth((top - 0.82) / 0.16) * smooth((floor - 0.2) / 0.3);
        nr += (r * gain - nr) * keep;
        ng += (g * gain - ng) * keep;
        nb += (b * gain - nb) * keep;
      }
      const double max = std::max({nr, ng, nb});
      if (curve != 0 && max > knee) {
        const double scale = (knee + (max - knee) / (1 + (max - knee) * curve)) / max;
        nr *= scale; ng *= scale; nb *= scale;
      }
      image.data[i] = t.toSrgb[step(nr)];
      image.data[i + 1] = t.toSrgb[step(ng)];
      image.data[i + 2] = t.toSrgb[step(nb)];
    }
  });
}

void grade(Image &image, double contrast, double saturation) {
  if (contrast == 0 && saturation == 0) return;
  const double k = 1 + contrast / 200, s = 1 + saturation / 100;
  parallelFor(image.height, [&](int begin, int end) {
    for (size_t i = size_t(begin) * image.width * 4; i < size_t(end) * image.width * 4; i += 4) {
      const double luma = luminance(image.data[i], image.data[i + 1], image.data[i + 2]);
      for (int c = 0; c < 3; c++) {
        const double v = (luma + (image.data[i + c] - luma) * s - 127.5) * k + 127.5;
        image.data[i + c] = uint8_t(std::max(0.0, std::min(255.0, v)) + 0.5);
      }
    }
  });
}
}  // namespace film
