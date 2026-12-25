# FilmForge requirements

- Build an original, open-source browser implementation inspired by AaronFilm's publicly described RAW-to-darkroom workflow.
- Use a real, explainable silver-halide-inspired model rather than a generic color preset: per-grain exposure, thresholded latent image, probabilistic development, dye-layer response, grain variation, and scan/output stages.
- Offer multiple distinct film stocks with different sensitivity, contrast, color response, grain size, and reciprocity behavior; represent reversal stocks with a distinct positive-image response rather than only renaming a negative preset.
- Provide an optional Developer Mode with custom neighborhood-spread, virtual-grain-population, grain-scale, and independent Luma/R/G/B tone-curve controls.
- Evaluate the emulation per output pixel with adjacent-pixel influence, spatially correlated grain, channel-specific latent-image response, and neighbor-driven halation.
- Allow local image import, browser camera capture when available, exposure and development controls, processing progress, grain microscope inspection, and local export.
- Keep image processing client-side and avoid a server/database dependency.
- Preserve a darkroom workstation aesthetic: near-black surfaces, amber safelight accents, technical labels, calm dense controls.
- Be explicit that this is a browser approximation of film chemistry, not a claim of matching AaronFilm's proprietary implementation or any exact stock emulsion.
