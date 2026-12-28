// C++ port of client/src/lib/filmEngine.ts and exportAdjust.ts. Keep the two in step:
// android/parity/compare.ts renders the same input through both and compares pixels.
#pragma once
#include <cstdint>
#include <functional>
#include <vector>
#include "stock.h"

namespace film {
/** 8-bit RGBA, rows packed with no padding. */
struct Image {
  int width = 0, height = 0;
  std::vector<uint8_t> data;
  Image() = default;
  Image(int w, int h) : width(w), height(h), data(size_t(w) * h * 4) {}
};

struct Controls {
  double exposure = 0, development = 0, temperature = 0, grain = 1, clump = 1, halation = 1, lens = 1;
  double shutter = 1.0 / 60;
  bool autoExposure = false;
  /** Moves the grain between video frames that look alike. Zero for photos. */
  uint32_t seed = 0;
};

using Progress = std::function<void(double)>;

double autoExposure(const Image &source);
Image develop(const Image &source, const Stock &stock, const Controls &controls, const Progress &progress = {});

/** Per channel, the gain that removes the film's cast at each brightness. Empty for black & white. */
struct FilmCurves {
  std::vector<float> gain[3];
  bool empty() const { return gain[0].empty(); }
};
FilmCurves filmCurves(const Stock &stock, Controls controls);

struct WhiteBalance {
  Triple white{1, 1, 1};
  bool hasWhite = false;
  FilmCurves curves;
};
WhiteBalance autoWhiteBalance(const Image &image, const FilmCurves &curves);

/** Exposure in stops; temperature and tint -100..100, warmer and more magenta when positive. */
void adjust(Image &image, double exposure, double temperature, double tint, const WhiteBalance *automatic);
/** App-only finishing: contrast and saturation, -100..100, applied to the encoded picture. */
void grade(Image &image, double contrast, double saturation);

/**
 * A size^3 colour table for the live viewfinder: colour and tone of a stock without grain,
 * halation or anything else that depends on neighbouring pixels. Laid out as an image
 * size*size wide and size high, red along x within each tile, green down, blue across tiles.
 */
Image previewLut(const Stock &stock, int size, bool balance);
}
