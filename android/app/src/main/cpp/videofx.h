// Video-only damage, applied to a developed frame: the faults of old film and tape.
#pragma once
#include <cmath>
#include <cstring>
#include "engine.h"
#include "parallel.h"

namespace film {
struct Damage {
  float dust = 0, lines = 0, glitch = 0, jitter = 0;  // each 0..1
};

/** A repeatable 0..1 value for a pair of whole numbers. */
inline float chance(uint32_t a, uint32_t b) {
  uint32_t n = a * 374761393u + b * 668265263u;
  n = (n ^ (n >> 13)) * 1274126177u;
  return float((n ^ (n >> 16)) >> 8) / 16777216.0f;
}

inline uint8_t byteOf(float v) { return uint8_t(v < 0 ? 0 : v > 255 ? 255 : v + 0.5f); }

/** Draws a soft round mark, pulling pixels toward [tone]. */
inline void mark(Image &image, float cx, float cy, float radius, float tone, float opacity) {
  for (int y = std::max(0, int(cy - radius - 1)); y <= std::min(image.height - 1, int(cy + radius + 1)); y++)
    for (int x = std::max(0, int(cx - radius - 1)); x <= std::min(image.width - 1, int(cx + radius + 1)); x++) {
      const float d = std::hypot(x - cx, y - cy);
      const float a = opacity * std::min(1.0f, std::max(0.0f, radius + 0.5f - d));
      uint8_t *p = &image.data[(size_t(y) * image.width + x) * 4];
      for (int c = 0; c < 3; c++) p[c] = byteOf(p[c] + (tone - p[c]) * a);
    }
}

/** [frame] counts the output frames; the same frame number always gets the same damage. */
inline void damage(Image &image, const Damage &amount, uint32_t frame) {
  const int w = image.width, h = image.height;
  const float unit = std::max(w, h) / 1000.0f;

  // Gate weave: the frame drifts a little, and now and then jumps.
  if (amount.jitter > 0) {
    float dx = (chance(frame, 1) - 0.5f) * 5 * unit * amount.jitter;
    float dy = (chance(frame, 2) - 0.5f) * 7 * unit * amount.jitter;
    if (chance(frame, 3) < 0.035f) dy += (chance(frame, 4) - 0.5f) * 40 * unit * amount.jitter;
    const float flicker = 1 + (chance(frame, 5) - 0.5f) * 0.14f * amount.jitter;
    const Image source = image;
    parallelFor(h, [&](int begin, int end) {
      for (int y = begin; y < end; y++)
        for (int x = 0; x < w; x++) {
          const float sx = std::min(float(w - 1), std::max(0.0f, x + dx)), sy = std::min(float(h - 1), std::max(0.0f, y + dy));
          const int x0 = int(sx), y0 = int(sy), x1 = std::min(x0 + 1, w - 1), y1 = std::min(y0 + 1, h - 1);
          const float fx = sx - x0, fy = sy - y0;
          for (int c = 0; c < 3; c++) {
            auto at = [&](int i, int j) { return float(source.data[(size_t(j) * w + i) * 4 + c]); };
            const float top = at(x0, y0) + (at(x1, y0) - at(x0, y0)) * fx;
            const float bottom = at(x0, y1) + (at(x1, y1) - at(x0, y1)) * fx;
            image.data[(size_t(y) * w + x) * 4 + c] = byteOf((top + (bottom - top) * fy) * flicker);
          }
        }
    });
  }

  // Tape corruption: short bursts in which bands of rows tear sideways and split into colours.
  if (amount.glitch > 0 && chance(frame / 4, 11) < 0.3f * amount.glitch) {
    const int bands = 1 + int(chance(frame, 12) * 4);
    for (int b = 0; b < bands; b++) {
      const int top = int(chance(frame, 20 + b) * h);
      const int tall = int((4 + chance(frame, 30 + b) * 45) * unit);
      const int shift = int((chance(frame, 40 + b) - 0.5f) * 90 * unit * amount.glitch);
      const int split = int((2 + chance(frame, 50 + b) * 10) * unit);
      std::vector<uint8_t> row(size_t(w) * 4);
      for (int y = top; y < std::min(h, top + tall); y++) {
        uint8_t *line = &image.data[size_t(y) * w * 4];
        std::memcpy(row.data(), line, row.size());
        for (int x = 0; x < w; x++)
          for (int c = 0; c < 3; c++) {
            const int from = std::min(w - 1, std::max(0, x + shift + (c - 1) * split));
            const float snow = (chance(frame * 7919u + y, x / 3) - 0.5f) * 36;
            line[size_t(x) * 4 + c] = byteOf(row[size_t(from) * 4 + c] + snow);
          }
      }
    }
  }

  // Scan lines, with a brighter band rolling down the picture.
  if (amount.lines > 0) {
    const float pitch = std::max(3.0f, 3.2f * unit);
    const float band = std::fmod(frame * 0.021f, 1.3f) * h;
    parallelFor(h, [&](int begin, int end) {
      for (int y = begin; y < end; y++) {
        const float wave = 0.5f + 0.5f * std::cos(6.2831853f * y / pitch);
        const float near = std::max(0.0f, 1 - std::fabs(y - band) / (0.07f * h));
        const float gain = 1 - 0.24f * amount.lines * wave + 0.07f * amount.lines * near;
        for (int x = 0; x < w; x++)
          for (int c = 0; c < 3; c++) {
            uint8_t &v = image.data[(size_t(y) * w + x) * 4 + c];
            v = byteOf(v * gain);
          }
      }
    });
  }

  if (amount.dust > 0) {
    // Specks and hairs last one frame.
    const int specks = int(chance(frame, 60) * 14 * amount.dust);
    for (int i = 0; i < specks; i++) {
      const float tone = chance(frame, 100 + i) < 0.7f ? 8 : 245;
      mark(image, chance(frame, 200 + i) * w, chance(frame, 300 + i) * h,
           (0.6f + std::pow(chance(frame, 400 + i), 3.0f) * 5) * unit, tone, 0.8f);
    }
    if (chance(frame, 61) < 0.12f * amount.dust) {
      float x = chance(frame, 62) * w, y = chance(frame, 63) * h, angle = chance(frame, 64) * 6.28f;
      for (int i = 0; i < 90; i++) {
        angle += (chance(frame, 500 + i) - 0.5f) * 0.7f;
        x += std::cos(angle) * unit * 1.6f;
        y += std::sin(angle) * unit * 1.6f;
        mark(image, x, y, 0.8f * unit, 10, 0.6f);
      }
    }
    // Scratches stay in place for a run of frames, wandering slightly.
    for (int i = 0; i < 3; i++) {
      const uint32_t run = (frame + i * 7) / (9 + i * 5);
      if (chance(run, 70 + i) > 0.4f * amount.dust) continue;
      const float x = chance(run, 80 + i) * w + (chance(frame, 90 + i) - 0.5f) * 3 * unit;
      const float tone = chance(run, 95 + i) < 0.75f ? 235 : 20;
      for (int y = 0; y < h; y++) {
        const float fade = 0.25f + 0.4f * chance(frame * 31u + i, y / 23);
        mark(image, x + std::sin(y * 0.004f + frame) * unit, float(y), 0.5f * unit, tone, fade);
      }
    }
  }
}
}  // namespace film
