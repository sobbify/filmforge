# FilmForge architecture

## Product shape
A single-page React/Vite app. The browser owns image decoding, camera capture, film simulation, progress state, gallery state, and PNG export. No image leaves the device.

## Design

Three candidate directions were considered: **Darkroom Instrument** (0.06): near-black photographic workstation with amber safelight accents; **Silver Halide Archive** (0.04): warm paper and ink-blue specimen cards; **Noir Exposure Lab** (0.03): monochrome editorial studio with red exposure marks. Chosen: Darkroom Instrument.

- **Design movement:** contemporary darkroom control surface with Swiss technical labeling and analog lab instrumentation.
- **Core principles:** instrument-first hierarchy; warm light against black; tactile controls; expose the process, not just the result.
- **Color philosophy:** charcoal lets photographs carry luminance; amber denotes active light/chemistry; muted blue-gray supports measurement; red is reserved for warnings and paused queues.
- **Layout paradigm:** a wide workbench: image stage in the center, stock and chemistry column at left, light table at right, microscope as a focused lower bay.
- **Signature elements:** amber safelight glow; monospace measurement labels; faint halide-dot texture in the microscope.
- **Interaction philosophy:** every control names the physical analogue it represents; progress feels like a tray moving through chemistry.
- **Animation:** restrained 180–260ms transitions; slow chemistry pulse only while processing; no decorative motion during capture.
- **Typography:** Space Grotesk for UI and headings, IBM Plex Mono for readings and process labels.
- **Brand essence:** a transparent local darkroom for curious photographers; precise, tactile, open.
- **Brand voice:** “Expose the emulsion.” / “The grain is the image.”
- **Wordmark:** FilmForge set in a compact technical wordmark with a small amber halide square.
- **Signature brand color:** safelight amber `#e4a15a`.

## Film model
See the pipeline in README.md. `filmStocks.ts` holds stock data, `filmEngine.ts` the simulation, `filmMicroscope.ts` the crystal view and `film.worker.ts` runs development off the main thread.

## State
All state is ephemeral React state. Imported images are held as data URLs and processed `ImageData`; gallery entries remain in memory until refresh. Export uses a browser download.
