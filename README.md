# filmforge
A open sourced film emulator.

`index.html` is a standalone build of the app. Open it in a browser; camera RAW needs the full app.

FilmForge is an open-source, browser-local camera and darkroom prototype inspired by the publicly described workflow of AaronFilm. It is written from scratch and does not copy AaronFilm source code, assets, branding, or implementation details.

## What the research established

The public App Store listing describes AaronFilm as an iPhone RAW camera and film darkroom. Its stated workflow is to start from a RAW negative, model how light exposes film and how individual grains develop, scan the finished negative, allow queued development, provide a grain microscope, and export locally. It names Liminal 640T as a tungsten-balanced stock and describes additional color and black-and-white stocks as Pro options. This project uses those public workflow ideas only; the stock names in this prototype are illustrative and are not intended to claim chemical identity or calibration against commercial emulsions.

## Film model

The engine is in `client/src/lib/filmEngine.ts`, with stock parameters in `filmStocks.ts`.

1. sRGB is decoded to linear light. Clipped highlights get estimated headroom, mostly for halation.
2. A per-stock sensitivity matrix, colour cast, white balance and reciprocity set each layer's exposure.
3. Light scatters in the emulsion and reflects off the base (halation), before development.
4. Fast, medium and slow crystal populations develop with the probability of absorbing at least four photons. This is computed statistically per pixel; individual crystals are not looped over.
5. DIR couplers add interlayer (saturation) and adjacency (edge) effects.
6. Grain is simulated per pixel (`filmCrystals.ts`): the crystals under each pixel develop by random draws, and the coating density is solved from RMS granularity. Colour film uses binomial counts (dye clouds level off). Black and white silver uses Poisson counts, so variance is proportional to developed silver (Nutting / Selwyn). Tri-X reversal takes its grain from the crystals that were not exposed. Development time changes which crystals develop, not how many were coated. One unit of push or pull moves mid grey about one stop. Clouds are sized in microns on the camera frame.
7. The density is scanned and printed. Reversal stock is viewed directly as a positive.

The grain microscope (`filmMicroscope.ts`) forms the latent image crystal by crystal: log-normal sizes (larger is more sensitive), a Poisson photon count for each, and development at four or more photons or by fog. Its developed fraction matches the renderer's probability tables. It draws a sparse sample and does not reproduce the print's exact noise pattern. Crystal habit (flat or cubic) affects the drawing only.

## Features

Thirteen stocks, local image import up to 6000 px on the long side and 16.7 megapixels, camera capture, selectable full/75%/50%/25% processing size, development in a background worker with live previews at internal processing stages, exposure, development, white balance, grain, halation and shutter controls, Developer Mode with curves, lossless PNG export at the processed dimensions and a grain microscope. Downscaling creates a processing copy and leaves the imported source unchanged. Everything runs in the browser.

## Stocks and accuracy

Portra 400, Ektar 100, Gold 200 and Provia 100F are informed by manufacturer descriptions and datasheets (see `datasheet-notes.md`). Liminal 640T, Impossible 640T, Vision3 500T and Technoir BW are reference-tuned looks. All numbers are hand-tuned approximations, not measured calibrations.

AaronFilm publishes no technical specification, so nothing here is verified against its output. FilmForge follows only its public description: a no-remjet tungsten stock, crystal development, a scanned negative and no added overlays. It takes already-processed images, not camera RAW.

## Liminal 640T reference fit

Liminal 640T keeps its original development response (`locked: true`) but shares the current grain model; a test checks that it still looks as tuned. It is fitted to two AaronFilm renders, a night airport apron and a daylight sky with direct sun, each against the phone JPEG of the same moment. Night: leave Auto EV on (about -2.1). Daylight sun shot: Auto EV reads 0, so set EV compensation to -2.1. Auto metering does not yet protect a sun in frame. The fit includes lens falloff (`vignette`). As a tungsten stock it renders neutral light blue; raise White Balance toward Warm to correct it. Two scenes are not a calibration; indoor, portrait and overcast pairs are still untested.

## Kodak and Fuji stock fits

Colour and tone for ten stocks (`filmFits.ts`) are fitted to spektrafilm renders built from datasheet curves. Mean colour difference on held-out pixels is about 3-4 delta E (CIE76). This is agreement with another simulation, not with scans of real film. Grain and halation are not part of the fit. spektrafilm is GPL-3.0; check that using its output this way suits your GPL-3.0 release.

## Tests

```bash
pnpm test:film
```

## Run locally

```bash
pnpm install
pnpm dev:static
```

Then open the printed local Vite URL. For a production bundle:

```bash
pnpm build:static
```

The project is licensed under GPL-3.0 (see [LICENSE](LICENSE) and [NOTICE.md](NOTICE.md)). Contributions that add measured stock data should include the source, measurement method, and license for that data.
