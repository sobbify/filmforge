# filmforge

*Note: Claude has been used for updates AFTER production was finalized and to just clean up the repo and bring tiny changes. The algorithm is human-written and no AI was used in such processes.*

An open source film emulator that runs in your browser. Your photos stay on your device.

**[Try it live](https://sobbify.github.io/filmforge/)**

There is also a native **Android app** with a film camera and editor: see [android/README.md](android/README.md).

| Phone JPEG | Liminal 640T, auto white balance, +0.7 EV |
| --- | --- |
| ![Original photo of St. Francis Church, Fort Kochi](docs/before.jpg) | ![The same photo developed with filmforge](docs/after.jpg) |

## What it does

- 15 still stocks and 5 Super 8 stocks
- Halation, crystal-based grain, couplers and print curves
- Exposure, development, white balance, grain, halation and shutter controls
- Developer Mode with tone curves, and a grain microscope
- Auto white balance, exposure, temperature and tint at export. Auto white balance first removes the film's own cast, measured from grey patches in shadows, mid-tones and highlights, then gently corrects what is left of the light in the photo
- Lossless PNG export, images up to 6000 px on the long side and 16.7 megapixels
- Camera capture and local image import. Camera RAW needs the full app, not the standalone `index.html`.

Auto exposure changes dark photos by at most 0.3 EV, and pulls down about 2 EV for a bright sky over deep shadows. Adjust EV compensation if a backlit subject comes out too dark.

Redscale 4700K is fitted to one day and one night AaronFilm render. The night scene needs about -1.3 EV compensation to match. Liminal 640T night shots now need about -2 EV to match their reference.

## Run it

The quickest way is to open `index.html` in a browser. To work on the code (Node 22, pnpm):

```bash
pnpm install
pnpm dev        # local dev server
pnpm build      # production bundle in dist/public
pnpm test       # film engine tests
```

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

## Stocks and accuracy

Portra 400, Ektar 100, Gold 200 and Provia 100F are informed by manufacturer descriptions and datasheets (see `datasheet-notes.md`). Liminal 640T, Impossible 640T, Vision3 500T and Technoir BW are reference-tuned looks. All numbers are hand-tuned approximations, not measured calibrations.

AaronFilm publishes no technical specification, so nothing here is verified against its output. FilmForge follows only its public description: a no-remjet tungsten stock, crystal development, a scanned negative and no added overlays.

## Liminal 640T reference fit

Liminal 640T keeps its original development response (`locked: true`) but shares the current grain model; a test checks that it still looks as tuned. It is fitted to two AaronFilm renders, a night airport apron and a daylight sky with direct sun, each against the phone JPEG of the same moment. Night: leave Auto EV on (about -2.1). Daylight sun shot: Auto EV reads 0, so set EV compensation to -2.1. Auto metering does not yet protect a sun in frame. The fit includes lens falloff (`vignette`). As a tungsten stock it renders neutral light blue; raise White Balance toward Warm to correct it. Two scenes are not a calibration; indoor, portrait and overcast pairs are still untested.

## Kodak and Fuji stock fits

Colour and tone for ten stocks (`filmFits.ts`) are fitted to spektrafilm renders built from datasheet curves. Mean colour difference on held-out pixels is about 3-4 delta E (CIE76). This is agreement with another simulation, not with scans of real film. Grain and halation are not part of the fit. spektrafilm is GPL-3.0; check that using its output this way suits your GPL-3.0 release.

## Contributing

Issues and pull requests are welcome, especially side-by-side comparisons with real film scans. If you add measured stock data, include the source, measurement method and licence.

## Background

Inspired by the publicly described workflow of the AaronFilm app. FilmForge is written from scratch, is not affiliated with AaronFilm, and copies no code or assets from it. Stock names refer to the looks being approximated; FilmForge is not affiliated with their makers.

## Licence

GPL-3.0. See [LICENSE](LICENSE) and [NOTICE.md](NOTICE.md).
