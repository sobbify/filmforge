#include "engine.h"
#include <algorithm>
#include <cmath>
#include "parallel.h"

namespace film {
namespace {
using Plane = std::vector<float>;

constexpr double APERTURE_AREA = 3.14159265358979323846 * 24 * 24;
constexpr double PI = 3.14159265358979323846;
constexpr double MID_GREY = 0.18;
constexpr int PHOTONS = 4;
constexpr double LUT_MIN = -5, LUT_MAX = 3.5;
constexpr int LUT_SIZE = 1024;
constexpr double LUT_SCALE = (LUT_SIZE - 1) / (LUT_MAX - LUT_MIN);
constexpr double AREA[3] = {1.6, 1, 0.65};
const double STOP = std::log10(2.0);
constexpr double DYE[3][3] = {{0.93, 0.05, 0.02}, {0.08, 0.86, 0.06}, {0.02, 0.12, 0.86}};

inline double clamp(double n, double lo = 0, double hi = 1) { return n < lo ? lo : n > hi ? hi : n; }
inline double smooth(double t) { return t * t * (3 - 2 * t); }
inline double jsRound(double v) { return std::floor(v + 0.5); }
inline uint8_t byte(double v) { return uint8_t(std::nearbyint(clamp(v, 0, 255))); }
inline double srgbToLinear(double v) { return v <= 0.04045 ? v / 12.92 : std::pow((v + 0.055) / 1.055, 2.4); }
inline double linearToSrgb(double v) { return v <= 0.0031308 ? v * 12.92 : 1.055 * std::pow(v, 1 / 2.4) - 0.055; }

const std::array<float, 256> &decodeTable() {
  static const auto table = [] {
    std::array<float, 256> t{};
    for (int i = 0; i < 256; i++) t[i] = float(srgbToLinear(i / 255.0));
    return t;
  }();
  return table;
}

const std::array<float, 4096> &normals() {
  static const auto table = [] {
    std::array<float, 4096> t{};
    double cdf = 0;
    int i = 0;
    for (double z = -5; z <= 5 && i < 4096; z += 0.0005) {
      cdf += std::exp(-z * z / 2) * 0.0005 / std::sqrt(2 * PI);
      while (i < 4096 && (i + 0.5) / 4096 <= cdf) t[i++] = float(z);
    }
    while (i < 4096) t[i++] = 4;
    return t;
  }();
  return table;
}

inline double hash(int x, int y, uint32_t seed) {
  uint32_t n = uint32_t(x) * 374761393u + uint32_t(y) * 668265263u + seed * 1442695041u;
  n = (n ^ (n >> 13)) * 1274126177u;
  return (n ^ (n >> 16)) / 4294967296.0;
}

uint32_t frameSeed(const Image &image) {
  const size_t length = image.data.size();
  const size_t step = 4 * std::max<size_t>(1, length / 4 / 4096);
  uint32_t n = uint32_t(image.width) * 31u + uint32_t(image.height);
  for (size_t i = 0; i < length; i += step) {
    const uint32_t rgb = image.data[i] | (image.data[i + 1] << 8) | (image.data[i + 2] << 16);
    n = (n ^ rgb) * 16777619u;
  }
  return n;
}

double clippedness(double peak) {
  const double t = clamp((peak - 0.8) / 0.2);
  return t * t * t;
}

/** Separable Gaussian: exact kernel for small radii, three box passes for large ones. */
void gaussianBlur(Plane &out, int w, int h, double sigma) {
  if (sigma < 0.25) return;
  auto pass = [&](int radius, const std::vector<float> *kernel) {
    for (int axis = 0; axis < 2; axis++) {
      const int len = axis ? h : w, count = axis ? w : h;
      const size_t stride = axis ? w : 1;
      parallelFor(count, [&](int begin, int end) {
        std::vector<float> line(len);
        for (int l = begin; l < end; l++) {
          const size_t base = axis ? l : size_t(l) * w;
          for (int i = 0; i < len; i++) line[i] = out[base + i * stride];
          const int last = len - 1;
          if (kernel) {
            for (int i = 0; i < len; i++) {
              double sum = 0;
              for (int k = -radius; k <= radius; k++) {
                const int j = i + k;
                sum += double(line[j < 0 ? 0 : j > last ? last : j]) * (*kernel)[k + radius];
              }
              out[base + i * stride] = float(sum);
            }
          } else {
            double sum = double(line[0]) * (radius + 1);
            for (int k = 1; k <= radius; k++) sum += line[std::min(k, last)];
            const double norm = 1.0 / (2 * radius + 1);
            for (int i = 0; i < len; i++) {
              out[base + i * stride] = float(sum * norm);
              sum += double(line[std::min(i + radius + 1, last)]) - line[std::max(i - radius, 0)];
            }
          }
        }
      });
    }
  };
  if (sigma < 2.5) {
    const int radius = int(std::ceil(sigma * 3));
    std::vector<float> kernel(radius * 2 + 1);
    double total = 0;
    for (int k = -radius; k <= radius; k++) {
      const double v = std::exp(-k * k / (2 * sigma * sigma));
      kernel[k + radius] = float(v);
      total += v;
    }
    for (auto &v : kernel) v = float(v / total);
    pass(radius, &kernel);
  } else {
    const int radius = std::max(1, int(jsRound((std::sqrt(4 * sigma * sigma + 1) - 1) / 2)));
    for (int i = 0; i < 3; i++) pass(radius, nullptr);
  }
}

double developProbability(double mean) {
  double term = std::exp(-mean), cdf = term;
  for (int i = 1; i < PHOTONS; i++) { term *= mean / i; cdf += term; }
  return clamp(1 - cdf);
}

double populationProbability(const Stock &stock, int p, double logH) {
  double sum = 0, weight = 0;
  for (double z = -3; z <= 3.001; z += 0.25) {
    const double w = std::exp(-z * z / 2);
    sum += w * developProbability(PHOTONS * std::pow(10, logH - stock.curve.centres[p] + z * stock.curve.spread));
    weight += w;
  }
  return sum / weight;
}

struct Emulsion {
  Plane density, probabilities[3];
  double dmax, fog, speedShift;
  Triple weights;
};

int grainCoverage(const Stock &stock) { return stock.process == Process::Bw ? 0 : 1; }

void developmentResponse(const Stock &stock, double development, double &fog, double &speedShift, double &dmax) {
  const Triple &weights = stock.curve.weights;
  const double base = stock.curve.dmax;
  fog = 0.008 + 0.025 * std::max(0.0, development);
  if (stock.locked) { speedShift = 0.12 * development; dmax = base * (1 + 0.2 * development); return; }
  if (development == 0) { speedShift = 0; dmax = base; return; }
  const bool reversal = stock.process == Process::Reversal;
  auto developedAt = [&](double logH, double floor) {
    double sum = 0;
    for (int p = 0; p < 3; p++) sum += weights[p] * populationProbability(stock, p, logH);
    return floor + (1 - floor) * sum;
  };
  const double normal = developedAt(development * STOP, 0.008);
  const double target = base * (reversal ? 1 - normal : normal);
  if (!reversal) {
    speedShift = 0.1 * development;
    dmax = target / developedAt(speedShift, fog);
    return;
  }
  const double pushed = base * (1 - 0.08 * development);
  double low = -1, high = 1;
  for (int i = 0; i < 30; i++) {
    const double mid = (low + high) / 2;
    if (pushed * (1 - developedAt(mid, fog)) > target) low = mid;
    else high = mid;
  }
  speedShift = (low + high) / 2;
  dmax = pushed;
}

Emulsion buildEmulsion(const Stock &stock, double development) {
  Emulsion e;
  e.weights = stock.curve.weights;
  developmentResponse(stock, development, e.fog, e.speedShift, e.dmax);
  for (int p = 0; p < 3; p++) {
    e.probabilities[p].resize(LUT_SIZE);
    for (int i = 0; i < LUT_SIZE; i++)
      e.probabilities[p][i] = float(populationProbability(stock, p, LUT_MIN + i / LUT_SCALE + e.speedShift));
  }
  e.density.resize(LUT_SIZE);
  const bool reversal = stock.process == Process::Reversal;
  for (int i = 0; i < LUT_SIZE; i++) {
    double a = 0;
    for (int p = 0; p < 3; p++) a += e.weights[p] * e.probabilities[p][i];
    const double developed = e.fog + (1 - e.fog) * a;
    e.density[i] = float(e.dmax * (reversal ? 1 - developed : developed));
  }
  return e;
}

inline double lookup(const Plane &table, double logH) {
  const double pos = clamp((logH - LUT_MIN) * LUT_SCALE, 0, LUT_SIZE - 1.001);
  const int i = int(pos);
  return table[i] + (double(table[i + 1]) - table[i]) * (pos - i);
}

int rmsIndex(const Stock &stock, const Emulsion &model) {
  const double target = stock.rmsAtGrey ? lookup(model.density, 0) : 1;
  int best = 0;
  for (int i = 1; i < LUT_SIZE; i++)
    if (std::abs(model.density[i] - target) < std::abs(model.density[best] - target)) best = i;
  return best;
}

double imageProbability(const Emulsion &e, int p, int index, bool unexposed) {
  const double q = e.fog + (1 - e.fog) * e.probabilities[p][index];
  return unexposed ? 1 - q : q;
}

double layerCoating(const Stock &stock, const Emulsion &e, int layer) {
  const int index = rmsIndex(stock, e);
  double variance = 0;
  for (int p = 0; p < 3; p++) {
    const double q = imageProbability(e, p, index, stock.silverReversal);
    variance += e.weights[p] * AREA[p] * q * (1 - grainCoverage(stock) * q);
  }
  const double sigma = stock.rms[layer] / 1000;
  return (e.dmax * e.dmax * variance) / (sigma * sigma * APERTURE_AREA);
}

double clumpGain(double reference, double cloud, double clump, double k) {
  const double base = 12.0 * 12.0, c = base + cloud * cloud;
  const double power = 1 / c + (2 * k) / (c + clump * clump / 2) + (k * k) / (c + clump * clump);
  return std::sqrt(1 / (base + reference * reference) / power);
}

double binomial(double n, double q, double u, double normal) {
  if (n <= 0 || q <= 0) return 0;
  if (q >= 1) return n;
  const bool flip = q > 0.5;
  const double p = flip ? 1 - q : q;
  double k;
  if (n * p < 10) {
    double term = std::exp(n * std::log1p(-p)), sum = term;
    for (k = 0; u > sum && k < n; k++) { term *= ((n - k) / (k + 1)) * (p / (1 - p)); sum += term; }
  } else {
    k = std::min(n, std::max(0.0, jsRound(n * p + normal * std::sqrt(n * p * (1 - p)))));
  }
  return flip ? n - k : k;
}

double poisson(double mean, double u, double normal) {
  if (mean >= 30) return std::max(0.0, jsRound(mean + normal * std::sqrt(mean)));
  int k = 0;
  double term = std::exp(-mean), sum = term;
  while (u > sum && k < 200) { term *= mean / ++k; sum += term; }
  return k;
}

/** Developed crystals of one population minus the expected number, per pixel, as density. */
Plane crystalNoise(const Emulsion &e, double coating, const Plane &logs, int w, int h, double pitch,
                   uint32_t seed, int p, int coverage, bool unexposed) {
  Plane noise(size_t(w) * h);
  const double mean = (coating * e.weights[p] * pitch * pitch) / AREA[p];
  const double whole = std::floor(mean), scale = (e.dmax * e.weights[p]) / mean;
  const double fixed = coverage * mean, base = std::floor(fixed);
  const auto &table = e.probabilities[p];
  const auto &normal = normals();
  parallelFor(h, [&](int begin, int end) {
    for (int y = begin; y < end; y++) {
      size_t i = size_t(y) * w;
      for (int x = 0; x < w; x++, i++) {
        const int position = int(clamp((logs[i] - LUT_MIN) * LUT_SCALE, 0, LUT_SIZE - 1) + 0.5);
        const double developed = e.fog + (1 - e.fog) * table[position];
        const double q = unexposed ? 1 - developed : developed;
        const double n = coverage == 1
          ? whole + (hash(x, y, seed + p * 101 + 50) < mean - whole ? 1 : 0)
          : base + (hash(x, y, seed + p * 101 + 50) < fixed - base ? 1 : 0);
        const double u = hash(x, y, seed + p * 101);
        double count = binomial(n, q, u, normal[int(u * 4096)]) - n * q;
        if (coverage < 1) {
          const double free = (1 - coverage) * mean * q, v = hash(x, y, seed + p * 101 + 77);
          count += poisson(free, v, normal[int(v * 4096)]) - free;
        }
        noise[i] = float(scale * count);
      }
    }
  });
  return noise;
}

/** Scan and print: positive linear output for a scanned density. */
struct PrintCurve {
  std::array<float, 2048> table;
  double low, scale;
  double operator()(double d) const {
    const double pos = clamp((d - low) * scale, 0, 2048 - 1.001);
    const int i = int(pos);
    return table[i] + (double(table[i + 1]) - table[i]) * (pos - i);
  }
};

PrintCurve makePrintCurve(const Stock &stock, const Emulsion &model) {
  PrintCurve curve;
  const int size = 2048;
  const double low = -0.6, high = model.dmax + 0.6;
  const double contrast = stock.print.contrast, knee = stock.print.knee, black = stock.print.black;
  const double white = std::max(knee + 0.02, stock.print.white);
  auto shoulder = [&](double v) { return v <= knee ? v : knee + (white - knee) * (1 - std::exp(-(v - knee) / (white - knee))); };
  if (stock.process == Process::Reversal) {
    auto t = [](double d) { return std::pow(10, -d); };
    const double tMin = t(lookup(model.density, -3.5)), tMax = t(lookup(model.density, 2.5));
    const double atGrey = clamp((t(lookup(model.density, 0)) - tMin) / (tMax - tMin), 1e-4, 0.999);
    const double gamma = std::log(MID_GREY) / std::log(atGrey);
    for (int i = 0; i < size; i++) {
      const double d = low + (high - low) * i / (size - 1);
      curve.table[i] = float(shoulder(std::pow(clamp((t(d) - tMin) / (tMax - tMin), 0, 1.2), gamma)));
    }
  } else {
    const double mid = lookup(model.density, 0);
    const double gammaRef = lookup(model.density, 0.5) - lookup(model.density, -0.5);
    const double base = MID_GREY * std::pow(10, contrast * (lookup(model.density, -4) - mid) / gammaRef);
    const double floor = base * black;
    for (int i = 0; i < size; i++) {
      const double d = low + (high - low) * i / (size - 1);
      const double linear = MID_GREY * std::pow(10, contrast * (d - mid) / gammaRef);
      curve.table[i] = float(shoulder(std::max(0.0, (linear - floor) * MID_GREY / (MID_GREY - floor))));
    }
  }
  curve.low = low;
  curve.scale = (size - 1) / (high - low);
  return curve;
}

Triple layerGains(const Stock &stock, const Controls &controls, double exposure) {
  const double ev = std::pow(2, exposure), warm = controls.temperature;
  const double seconds = std::max(1.0, controls.shutter);
  const Triple wb{std::pow(2, warm), 1, std::pow(2, -warm)};
  Triple out{};
  for (int c = 0; c < 3; c++) {
    const double p = stock.reciprocity - (stock.process == Process::Bw ? 0 : c * 0.012);
    out[c] = ev * stock.balance[c] * wb[c] * std::pow(seconds, p - 1);
  }
  return out;
}

Triple sceneExposure(const Stock &stock, const Triple &gains, double r, double g, double b) {
  const double boost = 1 + stock.headroom * clippedness((std::max({r, g, b}) + std::min({r, g, b})) / 2);
  r *= boost; g *= boost; b *= boost;
  Triple out{};
  for (int c = 0; c < 3; c++) {
    const Triple &s = stock.sensitivity[c];
    out[c] = (r * s[0] + g * s[1] + b * s[2]) * gains[c];
  }
  return out;
}

double lensTransmission(const Stock &stock, double lens, int x, int y, int w, int h) {
  const double falloff = stock.vignette * std::max(0.0, lens);
  if (falloff <= 0) return 1;
  const double half = 0.625 * std::max(w, h), dx = x + 0.5 - w / 2.0, dy = y + 0.5 - h / 2.0;
  const double f = 1 + falloff * (dx * dx + dy * dy) / (half * half);
  return 1 / (f * f);
}

/** Densities of the layers to display linear RGB, including the stock's colour finishing. */
Triple finish(const Stock &stock, const PrintCurve &print, double c, double m, double y) {
  if (stock.process == Process::Bw) { const double v = print(c); return {v, v, v}; }
  Triple rgb{};
  for (int k = 0; k < 3; k++) rgb[k] = print(c * DYE[k][0] + m * DYE[k][1] + y * DYE[k][2]);
  const double luma = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
  const double shadow = 1 - smooth(clamp(luma / 0.2));
  const double light = smooth(clamp((luma - 0.35) / 0.55));
  const double mid = (1 - shadow) * (1 - light);
  for (int k = 0; k < 3; k++)
    rgb[k] = luma + (rgb[k] - luma) * stock.saturation + stock.shadowTint[k] * shadow
      + stock.highlightTint[k] * light + stock.midTint[k] * mid;
  return rgb;
}
}  // namespace

double autoExposure(const Image &source) {
  const auto &decode = decodeTable();
  const int width = source.width, height = source.height;
  const int step = std::max(1, int(std::floor(std::sqrt(double(width) * height / 200000))));
  std::array<uint32_t, 1024> histogram{};
  double logSum = 0;
  int count = 0;
  for (int y = 0; y < height; y += step) for (int x = 0; x < width; x += step) {
    const size_t i = (size_t(y) * width + x) * 4;
    const double luma = 0.2126 * decode[source.data[i]] + 0.7152 * decode[source.data[i + 1]] + 0.0722 * decode[source.data[i + 2]];
    logSum += std::log(luma + 0.002);
    histogram[int(clamp(luma) * 1023)]++;
    count++;
  }
  const double average = std::max(1e-4, std::exp(logSum / count) - 0.002);
  double sceneEv;
  if (average > 0.35) {
    sceneEv = std::max(-1.0, -0.5 * std::log2(average / 0.35));
  } else if (average >= 0.12) {
    sceneEv = 0;
  } else {
    double above = 0;
    int bin = 1023;
    while (bin > 0 && (above += histogram[bin]) <= count * 0.001) bin--;
    const double peak = std::max(0.01, bin / 1023.0);
    const double night = smooth(clamp((peak - 0.5) / 0.3));
    const double keepDark = std::max(-2.5, std::log2(average / 0.12));
    const double lift = std::max(0.0, std::min(1.5, 0.7 * std::log2(0.8 / peak)));
    const double dim = smooth(clamp((0.12 - average) / 0.08));
    sceneEv = std::max(-0.3, std::min(0.3, night * keepDark + (1 - night) * dim * lift));
  }
  auto quantile = [&](double share) {
    double seen = 0;
    int bin = 0;
    while (bin < 1023 && (seen += histogram[bin]) < count * share) bin++;
    return bin / 1023.0;
  };
  const double backlit = smooth(clamp((quantile(0.95) - 0.55) / 0.2)) * smooth(clamp((0.08 - quantile(0.25)) / 0.05));
  sceneEv = std::min(sceneEv, sceneEv * (1 - backlit) - 2 * backlit);
  return std::max(-2.5, std::min(1.5, sceneEv));
}

Image develop(const Image &source, const Stock &stock, const Controls &controls, const Progress &progress) {
  const auto &decode = decodeTable();
  const int w = source.width, h = source.height;
  const size_t total = size_t(w) * h;
  const double pitch = stock.frame / std::max(w, h);
  const bool bw = stock.process == Process::Bw;
  const int layers = bw ? 1 : 3;
  auto report = [&](double p) { if (progress) progress(p); };
  report(0);
  const Emulsion model = buildEmulsion(stock, controls.development);
  const Emulsion standard = controls.development != 0 ? buildEmulsion(stock, 0) : model;

  // 1. Layer exposure in linear light.
  const double ev = controls.exposure + (controls.autoExposure ? autoExposure(source) : 0);
  const Triple gains = layerGains(stock, controls, ev);
  Plane exposure[3], lightSource(total);
  for (int c = 0; c < layers; c++) exposure[c].resize(total);
  parallelFor(h, [&](int begin, int end) {
    for (int y = begin; y < end; y++) for (int x = 0; x < w; x++) {
      const size_t p = size_t(y) * w + x;
      const double r = decode[source.data[p * 4]], g = decode[source.data[p * 4 + 1]], b = decode[source.data[p * 4 + 2]];
      lightSource[p] = float(1 + 5 * clippedness(std::max({r, g, b})));
      const Triple layered = sceneExposure(stock, gains, r, g, b);
      const double fall = lensTransmission(stock, controls.lens, x, y, w, h);
      for (int c = 0; c < layers; c++) {
        exposure[c][p] = float(layered[c]);
        exposure[c][p] = float(exposure[c][p] * fall);
      }
    }
  });
  report(0.1);

  // 2. Scatter inside the emulsion, then light reflected off the base (halation).
  for (int c = 0; c < layers; c++) gaussianBlur(exposure[c], w, h, stock.scatter[c] / pitch);
  const double halation = stock.halation * std::max(0.0, controls.halation);
  if (halation > 0) {
    Plane through(total), halo(total);
    for (size_t p = 0; p < total; p++) {
      const double light = bw ? exposure[0][p]
        : exposure[0][p] * 0.65 + exposure[1][p] * 0.3 + exposure[2][p] * 0.05;
      through[p] = float(light * lightSource[p]);
    }
    const double rings[3][2] = {{70, 0.5}, {200, 0.35}, {560, 0.15}};
    for (const auto &ring : rings) {
      Plane spread = through;
      gaussianBlur(spread, w, h, ring[0] / pitch);
      for (size_t p = 0; p < total; p++) halo[p] = float(halo[p] + spread[p] * ring[1]);
    }
    for (int c = 0; c < layers; c++) {
      const double amount = halation * stock.halationRoute[c];
      for (size_t p = 0; p < total; p++) exposure[c][p] = float((exposure[c][p] + halo[p] * amount) / (1 + amount));
    }
  }
  Plane().swap(lightSource);
  report(0.35);

  // 3. Development of the crystal populations.
  Plane *logs = exposure;
  Plane density[3];
  for (int c = 0; c < layers; c++) {
    density[c].resize(total);
    parallelFor(h, [&](int begin, int end) {
      for (size_t p = size_t(begin) * w; p < size_t(end) * w; p++) {
        const double logH = std::log10(std::max(double(exposure[c][p]), 1e-7) / MID_GREY);
        logs[c][p] = float(logH);
        density[c][p] = float(lookup(model.density, logH));
      }
    });
  }
  report(0.5);

  // 4. DIR couplers.
  if (stock.couplers > 0 || stock.adjacency > 0) {
    Plane diffused[3], edge[3];
    for (int c = 0; c < layers; c++) {
      diffused[c] = density[c];
      gaussianBlur(diffused[c], w, h, 25 / pitch);
      edge[c] = density[c];
      gaussianBlur(edge[c], w, h, std::max(0.7, 18 / pitch));
    }
    for (size_t p = 0; p < total; p++) {
      for (int c = 0; c < layers; c++) {
        const double own = density[c][p];
        double value = own + stock.adjacency * (own - edge[c][p]);
        if (layers == 3) value += stock.couplers * (own - (double(diffused[(c + 1) % 3][p]) + diffused[(c + 2) % 3][p]) / 2);
        density[c][p] = float(clamp(value, 0, model.dmax * 1.15));
      }
    }
  }
  report(0.65);

  // 5. Granularity from per-pixel crystal counts.
  const double graininess = 1 + 0.15 * controls.development;
  if (std::max(0.0, controls.grain) * graininess > 0) {
    const double strength = std::max(0.0, controls.grain) * graininess * (standard.dmax / model.dmax);
    const double sigma = stock.cloud / 2, clumpSigma = 2.5 * stock.cloud;
    const double k = 0.6 * std::max(0.0, controls.clump);
    auto usable = [&](double um) { return um / pitch >= 0.25 ? um : 0.0; };
    const uint32_t seed = frameSeed(source) + controls.seed;
    const int coverage = grainCoverage(stock);
    const double sign = stock.process == Process::Reversal || stock.silverReversal ? -1 : 1;
    for (int c = 0; c < layers; c++) {
      const double coating = layerCoating(stock, standard, c);
      Plane grain(total);
      for (int size = 0; size < 3; size++) {
        const double own = sigma * std::sqrt(AREA[size]);
        Plane field = crystalNoise(model, coating, logs[c], w, h, pitch,
          seed + 1009u + uint32_t(c) * 7919u + uint32_t(stock.speed), size, coverage, stock.silverReversal);
        gaussianBlur(field, w, h, own / pitch);
        const double gain = clumpGain(0, usable(own), usable(clumpSigma), usable(clumpSigma) != 0 ? k : 0);
        for (size_t p = 0; p < total; p++) grain[p] = float(grain[p] + gain * field[p]);
      }
      Plane mottle;
      if (k > 0 && usable(clumpSigma) != 0) {
        mottle = grain;
        gaussianBlur(mottle, w, h, clumpSigma / pitch);
      }
      for (size_t p = 0; p < total; p++)
        density[c][p] = float(density[c][p] + sign * strength * (grain[p] + (mottle.empty() ? 0 : k * mottle[p])));
      report(0.65 + 0.25 * (c + 1) / layers);
    }
  }

  // 6. Scan, print and colour finishing.
  const PrintCurve print = makePrintCurve(stock, standard);
  std::vector<float> encode(4097);
  for (int i = 0; i <= 4096; i++) encode[i] = float(linearToSrgb(i / 4096.0));
  Image out(w, h);
  parallelFor(h, [&](int begin, int end) {
    for (int y = begin; y < end; y++) for (int x = 0; x < w; x++) {
      const size_t p = size_t(y) * w + x;
      const Triple rgb = bw ? finish(stock, print, density[0][p], 0, 0)
                            : finish(stock, print, density[0][p], density[1][p], density[2][p]);
      const double dither = hash(x, y, 77) - 0.5;
      for (int k = 0; k < 3; k++) out.data[p * 4 + k] = byte(encode[int(clamp(rgb[k]) * 4096 + 0.5)] * 255.0 + dither);
      out.data[p * 4 + 3] = 255;
    }
  });
  report(1);
  return out;
}

Image previewLut(const Stock &stock, int size, bool balance) {
  const auto &decode = decodeTable();
  const bool bw = stock.process == Process::Bw;
  const Emulsion model = buildEmulsion(stock, 0);
  const PrintCurve print = makePrintCurve(stock, model);
  const Triple gains = layerGains(stock, Controls{}, 0);
  Image out(size * size, size);
  for (int blue = 0; blue < size; blue++) for (int green = 0; green < size; green++) for (int red = 0; red < size; red++) {
    auto linear = [&](int i) { return double(decode[int(jsRound(i * 255.0 / (size - 1)))]); };
    const Triple exposed = sceneExposure(stock, gains, linear(red), linear(green), linear(blue));
    Triple density{0, 0, 0};
    const int layers = bw ? 1 : 3;
    for (int c = 0; c < layers; c++) density[c] = lookup(model.density, std::log10(std::max(exposed[c], 1e-7) / MID_GREY));
    if (!bw) {  // couplers on a flat field
      const Triple own = density;
      for (int c = 0; c < 3; c++)
        density[c] = clamp(own[c] + stock.couplers * (own[c] - (own[(c + 1) % 3] + own[(c + 2) % 3]) / 2), 0, model.dmax * 1.15);
    }
    const Triple rgb = finish(stock, print, density[0], density[1], density[2]);
    const size_t at = (size_t(green) * size * size + blue * size + red) * 4;
    for (int k = 0; k < 3; k++) out.data[at + k] = byte(linearToSrgb(clamp(rgb[k])) * 255);
    out.data[at + 3] = 255;
  }
  if (balance) {
    const FilmCurves curves = filmCurves(stock, Controls{});
    if (!curves.empty()) {
      WhiteBalance wb;
      wb.hasWhite = true;
      wb.curves = curves;
      adjust(out, 0, 0, 0, &wb);
    }
  }
  return out;
}
}  // namespace film
