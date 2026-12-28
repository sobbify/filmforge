#pragma once
#include <array>

namespace film {
using Triple = std::array<double, 3>;
enum class Process { Negative, Bw, Reversal };
struct Curve { Triple centres, weights; double spread, dmax; };
struct Print { double contrast, knee, black, white; };

/** One film stock. Field meanings are documented in client/src/lib/filmStocks.ts. */
struct Stock {
  const char *id, *name, *descriptor;
  Process process;
  int speed;
  Triple balance;
  std::array<Triple, 3> sensitivity;
  double headroom, halation;
  Triple halationRoute, rms;
  double cloud, frame;
  bool silverReversal, locked, rmsAtGrey;
  Triple scatter;
  Curve curve;
  double couplers, adjacency;
  Print print;
  double saturation;
  Triple shadowTint, highlightTint, midTint;
  bool autoWhiteBalance;
  double reciprocity, vignette;
};
}
