# filmforge for Android

A native camera and darkroom: Kotlin, Android views and Camera2 for the app, C++ for the film
engine. The web app in `client/` is a separate target and does not change.

## Get the app

Download `filmforge.apk` from the repository's **Releases** page and open it on the phone.
Android asks you to allow installs from your browser the first time. Needs Android 10 or newer.

## What is in it

- **Camera:** live preview of each stock, tap to focus and meter, pinch to zoom, exposure slider,
  flash, self-timer, grid, front and back cameras, volume-key shutter. Hold the viewfinder to see
  the picture without the film.
- **Editor:** open or share any photo into it. All stocks, film controls, auto white balance,
  exposure, warmth, tint, contrast, saturation, crop with fixed shapes, straighten, rotate and mirror.
- **Video:** record up to 60 seconds in any stock, or import a clip. Every frame is developed
  with the full engine, with optional dust, scan lines, glitches and jitter at 16 to 30 frames a
  second. Developing takes many times longer than the clip. Videos go to `Movies/FilmForge`.
- Shots go to `Pictures/FilmForge`, with the untouched camera JPEG in `Originals`. No internet
  permission.

The viewfinder shows colour, tone and lens falloff. Grain and halation depend on neighbouring
pixels, so they appear once the photo is developed.

Not in the app yet: RAW, Developer Mode tone curves, the shutter/reciprocity control and the
grain microscope.

## AI Framer and No distractions

AI Framer is off until turned on from the camera's quick settings. Bundled models find people, faces and other
subjects on the phone; written composition guidelines in `framer/Composer.kt` turn that into advice. It is not a
model trained to judge taste. Frames are analysed in memory and never uploaded. Accepting a suggested frame saves
a second, framed copy beside the whole photo. The model runtime sits behind `VisionModel`, so it can be swapped.

No distractions locks pictures inside the app for an hour. New shots are kept in app-private storage and published
afterwards. Uninstalling or clearing the app's data during that hour deletes them.

## Build it

Open `android/` in Android Studio, or with the SDK and Gradle 8.11.1 installed:

```bash
gradle -p android assembleRelease
```

GitHub Actions builds the APK on every push that touches the app or the engine. To publish one:

```bash
git tag v1.0.0
git push origin v1.0.0
```

### Sign releases with your own key (do this before the first public release)

Android only updates an app in place when the new APK has the same signature. Make a key once,
keep it safe, and never commit it:

```bash
keytool -genkeypair -v -keystore filmforge.keystore -alias filmforge -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 filmforge.keystore   # macOS: base64 -i filmforge.keystore
```

Add these under **Settings → Secrets and variables → Actions**: `ANDROID_KEYSTORE_BASE64` (the
output above), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` (`filmforge`) and
`ANDROID_KEY_PASSWORD`.

## Keeping the two engines in step

`app/src/main/cpp` is a port of `client/src/lib/filmEngine.ts` and `exportAdjust.ts`.

- After changing a stock, run `npx tsx scripts/android-stocks.ts` and commit the header.
- After changing the engine, make the same change in C++ and run
  `npx tsx android/parity/compare.ts` (needs `g++`). CI runs both checks.
