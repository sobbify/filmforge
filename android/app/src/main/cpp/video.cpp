// The bridge between VideoFrames.kt and the engine: colour conversion, finishing and damage.
#include <android/bitmap.h>
#include <jni.h>
#include <cstring>
#include "engine.h"
#include "stocks_generated.h"
#include "videofx.h"

namespace {
struct Pixels {
  JNIEnv *env;
  jobject bitmap;
  AndroidBitmapInfo info{};
  void *data = nullptr;
  Pixels(JNIEnv *e, jobject b) : env(e), bitmap(b) {
    if (AndroidBitmap_getInfo(env, bitmap, &info) != 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        AndroidBitmap_lockPixels(env, bitmap, &data) != 0)
      data = nullptr;
  }
  ~Pixels() {
    if (data) AndroidBitmap_unlockPixels(env, bitmap);
  }
  uint8_t *row(int y) const { return static_cast<uint8_t *>(data) + size_t(y) * info.stride; }
};

/** Where pixel (x, y) of the upright picture lives in a stored frame turned by [rotation]. */
inline void stored(int x, int y, int w, int h, int rotation, int &sx, int &sy) {
  switch (rotation) {
    case 90: sx = y; sy = w - 1 - x; break;
    case 180: sx = w - 1 - x; sy = h - 1 - y; break;
    case 270: sx = h - 1 - y; sy = x; break;
    default: sx = x; sy = y;
  }
}

// Kept from the first frame, so white balance does not pump through a clip.
film::WhiteBalance held;
}  // namespace

extern "C" {
JNIEXPORT void JNICALL Java_com_sobbify_filmforge_VideoFrames_toBitmap(
    JNIEnv *env, jobject, jobject yBuffer, jobject uBuffer, jobject vBuffer, jint yRow, jint uRow, jint vRow,
    jint yStep, jint uStep, jint vStep, jint left, jint top, jint rotation, jboolean bt709, jboolean full,
    jobject target) {
  const auto *ys = static_cast<const uint8_t *>(env->GetDirectBufferAddress(yBuffer));
  const auto *us = static_cast<const uint8_t *>(env->GetDirectBufferAddress(uBuffer));
  const auto *vs = static_cast<const uint8_t *>(env->GetDirectBufferAddress(vBuffer));
  Pixels out(env, target);
  if (!ys || !us || !vs || !out.data) return;
  const int w = int(out.info.width), h = int(out.info.height);
  const float kr = bt709 ? 0.2126f : 0.299f, kb = bt709 ? 0.0722f : 0.114f, kg = 1 - kr - kb;
  const float yScale = full ? 1.0f : 255.0f / 219, cScale = full ? 1.0f : 255.0f / 224;
  const float yZero = full ? 0.0f : 16.0f;
  film::parallelFor(h, [&](int begin, int end) {
    for (int y = begin; y < end; y++) {
      uint8_t *line = out.row(y);
      for (int x = 0; x < w; x++) {
        int sx, sy;
        stored(x, y, w, h, rotation, sx, sy);
        sx += left;
        sy += top;
        const float luma = (ys[size_t(sy) * yRow + size_t(sx) * yStep] - yZero) * yScale;
        const float cb = (us[size_t(sy / 2) * uRow + size_t(sx / 2) * uStep] - 128) * cScale;
        const float cr = (vs[size_t(sy / 2) * vRow + size_t(sx / 2) * vStep] - 128) * cScale;
        const float r = luma + 2 * (1 - kr) * cr, b = luma + 2 * (1 - kb) * cb;
        line[x * 4] = film::byteOf(r);
        line[x * 4 + 1] = film::byteOf((luma - kr * r - kb * b) / kg);
        line[x * 4 + 2] = film::byteOf(b);
        line[x * 4 + 3] = 255;
      }
    }
  });
}

/** BT.709, limited range, 4:2:0. */
JNIEXPORT void JNICALL Java_com_sobbify_filmforge_VideoFrames_toPlanes(
    JNIEnv *env, jobject, jobject source, jobject yBuffer, jobject uBuffer, jobject vBuffer, jint yRow, jint uRow,
    jint vRow, jint yStep, jint uStep, jint vStep) {
  auto *ys = static_cast<uint8_t *>(env->GetDirectBufferAddress(yBuffer));
  auto *us = static_cast<uint8_t *>(env->GetDirectBufferAddress(uBuffer));
  auto *vs = static_cast<uint8_t *>(env->GetDirectBufferAddress(vBuffer));
  Pixels in(env, source);
  if (!ys || !us || !vs || !in.data) return;
  const int w = int(in.info.width), h = int(in.info.height);
  film::parallelFor(h / 2, [&](int begin, int end) {
    for (int half = begin; half < end; half++)
      for (int hx = 0; hx < w / 2; hx++) {
        float cb = 0, cr = 0;
        for (int j = 0; j < 2; j++)
          for (int i = 0; i < 2; i++) {
            const int x = hx * 2 + i, y = half * 2 + j;
            const uint8_t *p = in.row(y) + x * 4;
            const float luma = 0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2];
            ys[size_t(y) * yRow + size_t(x) * yStep] = film::byteOf(16 + luma * 219 / 255);
            cb += (p[2] - luma) / 1.8556f;
            cr += (p[0] - luma) / 1.5748f;
          }
        us[size_t(half) * uRow + size_t(hx) * uStep] = film::byteOf(128 + cb / 4 * 224 / 255);
        vs[size_t(half) * vRow + size_t(hx) * vStep] = film::byteOf(128 + cr / 4 * 224 / 255);
      }
  });
}

/** Balances (when the stock asks) and damages a developed frame in place. */
JNIEXPORT void JNICALL Java_com_sobbify_filmforge_VideoFrames_finish(
    JNIEnv *env, jobject, jobject bitmap, jint index, jboolean balance, jboolean first, jfloat exposure,
    jfloatArray effects, jint frame) {
  if (index < 0 || index >= film::STOCK_COUNT) return;
  float e[4];
  env->GetFloatArrayRegion(effects, 0, 4, e);
  Pixels out(env, bitmap);
  if (!out.data) return;
  try {
    film::Image image(int(out.info.width), int(out.info.height));
    const size_t bytes = size_t(image.width) * 4;
    for (int y = 0; y < image.height; y++) std::memcpy(&image.data[y * bytes], out.row(y), bytes);
    if (balance) {
      if (first) {
        film::Controls controls;
        controls.exposure = exposure;
        held = film::autoWhiteBalance(image, film::filmCurves(film::STOCKS[index], controls));
      }
      const auto plain = image.data;
      film::adjust(image, 0, 0, 0, &held);
      // Same default strength as Film.WB_STRENGTH: three parts balanced, one part as developed.
      for (size_t i = 0; i < plain.size(); i++) image.data[i] = uint8_t((image.data[i] * 3 + plain[i] + 2) / 4);
    }
    film::damage(image, {e[0], e[1], e[2], e[3]}, uint32_t(frame));
    for (int y = 0; y < image.height; y++) std::memcpy(out.row(y), &image.data[y * bytes], bytes);
  } catch (const std::exception &) {
    env->ThrowNew(env->FindClass("java/lang/OutOfMemoryError"), "Not enough memory for this video");
  }
}
}
