// The bridge between Film.kt and the engine. Array layouts are documented there.
#include <android/bitmap.h>
#include <jni.h>
#include <cstring>
#include <new>
#include <stdexcept>
#include <string>
#include "engine.h"
#include "stocks_generated.h"

namespace {
void fail(JNIEnv *env, const char *type, const char *message) {
  if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass(type), message);
}

/** Runs body, turning C++ exceptions into Java ones. */
template <class Body> void guarded(JNIEnv *env, const Body &body) {
  try {
    body();
  } catch (const std::bad_alloc &) {
    fail(env, "java/lang/OutOfMemoryError", "Not enough memory for this image size");
  } catch (const std::exception &e) {
    fail(env, "java/lang/RuntimeException", e.what());
  }
}

const film::Stock &stockAt(int index) {
  if (index < 0 || index >= film::STOCK_COUNT) throw std::out_of_range("unknown stock");
  return film::STOCKS[index];
}

struct Locked {
  JNIEnv *env;
  jobject bitmap;
  AndroidBitmapInfo info{};
  void *pixels = nullptr;
  Locked(JNIEnv *e, jobject b) : env(e), bitmap(b) {
    if (AndroidBitmap_getInfo(env, bitmap, &info) != 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888)
      throw std::runtime_error("expected an ARGB_8888 bitmap");
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != 0) throw std::runtime_error("could not lock the bitmap");
  }
  ~Locked() { AndroidBitmap_unlockPixels(env, bitmap); }
  uint8_t *row(int y) const { return static_cast<uint8_t *>(pixels) + size_t(y) * info.stride; }
};

film::Image read(JNIEnv *env, jobject bitmap) {
  Locked locked(env, bitmap);
  film::Image image(locked.info.width, locked.info.height);
  const size_t bytes = size_t(image.width) * 4;
  for (int y = 0; y < image.height; y++) std::memcpy(&image.data[y * bytes], locked.row(y), bytes);
  return image;
}

void write(JNIEnv *env, const film::Image &image, jobject bitmap) {
  Locked locked(env, bitmap);
  if (int(locked.info.width) != image.width || int(locked.info.height) != image.height)
    throw std::runtime_error("bitmap sizes differ");
  const size_t bytes = size_t(image.width) * 4;
  for (int y = 0; y < image.height; y++) std::memcpy(locked.row(y), &image.data[y * bytes], bytes);
}

film::Controls controlsFrom(const float *v) {
  film::Controls c;
  c.autoExposure = v[0] != 0;
  c.exposure = v[1];
  c.development = v[2];
  c.temperature = v[3];
  c.grain = v[4];
  c.clump = v[5];
  c.halation = v[6];
  c.lens = v[7];
  c.seed = uint32_t(v[8]);
  return c;
}
}  // namespace

extern "C" {
JNIEXPORT jint JNICALL Java_com_sobbify_filmforge_Film_stockCount(JNIEnv *, jobject) { return film::STOCK_COUNT; }

JNIEXPORT jobjectArray JNICALL Java_com_sobbify_filmforge_Film_stockInfo(JNIEnv *env, jobject, jint index) {
  jobjectArray out = nullptr;
  guarded(env, [&] {
    const film::Stock &stock = stockAt(index);
    const std::string vignette = std::to_string(stock.vignette);
    const char *values[] = {stock.id, stock.name, stock.descriptor, stock.autoWhiteBalance ? "1" : "0", vignette.c_str()};
    out = env->NewObjectArray(5, env->FindClass("java/lang/String"), nullptr);
    for (int i = 0; i < 5; i++) {
      jstring s = env->NewStringUTF(values[i]);
      env->SetObjectArrayElement(out, i, s);
      env->DeleteLocalRef(s);
    }
  });
  return out;
}

/** Returns the exposure actually used, including the automatic part. */
JNIEXPORT jfloat JNICALL Java_com_sobbify_filmforge_Film_develop(
    JNIEnv *env, jobject, jobject source, jobject target, jint index, jfloatArray settings) {
  float used = 0;
  guarded(env, [&] {
    float v[9];
    env->GetFloatArrayRegion(settings, 0, 9, v);
    film::Controls controls = controlsFrom(v);
    const film::Image input = read(env, source);
    if (controls.autoExposure) controls.exposure += film::autoExposure(input);
    controls.autoExposure = false;
    used = float(controls.exposure);
    write(env, film::develop(input, stockAt(index), controls), target);
  });
  return used;
}

JNIEXPORT void JNICALL Java_com_sobbify_filmforge_Film_finish(
    JNIEnv *env, jobject, jobject developed, jobject target, jint index, jfloatArray settings,
    jfloat usedExposure, jfloatArray finishing) {
  guarded(env, [&] {
    float v[9], f[6];
    env->GetFloatArrayRegion(settings, 0, 9, v);
    env->GetFloatArrayRegion(finishing, 0, 6, f);
    film::Image image = read(env, developed);
    film::WhiteBalance balance;
    if (f[0] != 0) {
      film::Controls controls = controlsFrom(v);
      controls.exposure = usedExposure;
      balance = film::autoWhiteBalance(image, film::filmCurves(stockAt(index), controls));
    }
    film::adjust(image, f[1], f[2], f[3], f[0] != 0 ? &balance : nullptr);
    film::grade(image, f[4], f[5]);
    write(env, image, target);
  });
}

JNIEXPORT jbyteArray JNICALL Java_com_sobbify_filmforge_Film_previewLut(
    JNIEnv *env, jobject, jint index, jint size, jboolean balance) {
  jbyteArray out = nullptr;
  guarded(env, [&] {
    const film::Image lut = film::previewLut(stockAt(index), size, balance);
    out = env->NewByteArray(jsize(lut.data.size()));
    env->SetByteArrayRegion(out, 0, jsize(lut.data.size()), reinterpret_cast<const jbyte *>(lut.data.data()));
  });
  return out;
}
}
