// Host-side runner for compare.ts. Not part of the app.
//   engine <stock> <width> <height> <in.rgba> <out.rgba> <auto exposure 0|1> <exposure> <development> <balance 0|1>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include "engine.h"
#include "stocks_generated.h"

int main(int argc, char **argv) {
  if (argc != 10) { std::fprintf(stderr, "wrong arguments\n"); return 2; }
  const film::Stock *stock = nullptr;
  for (const auto &s : film::STOCKS) if (!std::strcmp(s.id, argv[1])) stock = &s;
  if (!stock) { std::fprintf(stderr, "unknown stock %s\n", argv[1]); return 2; }
  film::Image in(std::atoi(argv[2]), std::atoi(argv[3]));
  FILE *f = std::fopen(argv[4], "rb");
  if (!f || std::fread(in.data.data(), 1, in.data.size(), f) != in.data.size()) return 1;
  std::fclose(f);
  film::Controls controls;
  controls.autoExposure = std::atoi(argv[6]) != 0;
  controls.exposure = std::atof(argv[7]);
  controls.development = std::atof(argv[8]);
  film::Image out = film::develop(in, *stock, controls);
  if (std::atoi(argv[9])) {
    film::Controls resolved = controls;
    if (resolved.autoExposure) resolved.exposure += film::autoExposure(in);
    resolved.autoExposure = false;
    const auto wb = film::autoWhiteBalance(out, film::filmCurves(*stock, resolved));
    film::adjust(out, 0, 0, 0, &wb);
  }
  f = std::fopen(argv[5], "wb");
  if (!f || std::fwrite(out.data.data(), 1, out.data.size(), f) != out.data.size()) return 1;
  std::fclose(f);
  return 0;
}
