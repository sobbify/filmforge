# Film datasheet notes

Sources consulted 2026-12-24:

- Kodak Professional Portra 400 technical data, E-4050: https://kodakprofessional.com/sites/default/files/2025-07/e4050.pdf
  - ISO 400 daylight; ISO 125 with 3400K photolamp + 80B; ISO 100 with 3200K tungsten + 80A.
  - Official description: finest-grain high-speed color negative; natural skin tones, superb color reproduction, broad lighting range.
  - C-41 / Kodak Flexicolor processing.
  - Uses T-Grain emulsions, antenna dye sensitization, DIR couplers, optimized spectral sensitivity and image modifier chemistry.
  - Official characteristic, spectral dye-density, spectral-sensitivity and MTF curves are included in the PDF.
  - Kodak's example normal negative red-filter density values: gray card 0.77–0.87; lightest paper-gray-scale step 1.13–1.23.

- Kodak Professional Ektar 100 technical data, E-4046: https://www.kodakprofessional.com/sites/default/files/2025-07/e4046.pdf
  - ISO 100 daylight; ISO 32 with 3400K photolamp + 80B; ISO 25 with 3200K tungsten + 80A.
  - Official description: finest-grain color negative, high saturation, ultra-vivid color, smooth grain, high sharpness.
  - C-41 / Kodak Flexicolor processing.
  - Uses T-Grain and advanced cubic emulsions, proprietary development accelerators, DIR couplers, optimized spectral sensitivity.
  - Official characteristic/spectral/dye-density curves are included; red-filter gray-card density guide 0.77–0.87.

- Fujichrome Provia 100F Professional RDPIII datasheet AF3-036E: https://asset.fujifilm.com/master/emea/files/2020-10/2c27854d5609945fbe7e48afc61f815d/films_provia-100f_datasheet_01.pdf
  - ISO 100 daylight; ISO 32 under 3200K tungsten with 80A.
  - Color reversal / E-6 family, not C-41 negative.
  - RMS granularity 8; very high sharpness; vivid but faithful color; rich tone reproduction; controlled gradation.
  - Datasheet states exposure/density compensation tolerance around -1/2 to +2 stops with minimal color-balance/gradation variation.
  - Datasheet includes characteristic, spectral sensitivity, spectral dye-density and MTF curves.

Implementation note: FilmForge currently models a common negative-to-positive scan path. Ektar 100 can be added directly to that path. Provia 100F should eventually use a distinct reversal-film branch with direct positive dye-layer behavior and E-6-style contrast, rather than pretending it is a C-41 negative. Stock parameters below are datasheet-informed approximations, not official manufacturer calibration data.

## Added Kodak stocks (consulted 2026-12-24)

| Stock | Sheet | Published grain figure | Source |
| --- | --- | --- | --- |
| Portra 160 | E-4051 | PGI 28 | https://kodakprofessional.com/sites/default/files/2025-07/e4051.pdf |
| Portra 800 | E-4040 | PGI 48 | https://kodakprofessional.com/sites/default/files/2025-07/e4040.pdf |
| Gold 200 | E-7022 | PGI 44 | https://kodakprofessional.com/sites/default/files/wysiwyg/pro/resources/E7022%20Gold%20tech%20sheet.pdf |
| UltraMax 400 | E-7023 | PGI 46 | https://business.kodakmoments.com/sites/default/files/files/resources/E7023_max_400.pdf |
| Ektachrome E100 | E-4000 | RMS 8 | https://business.kodakmoments.com/sites/default/files/files/products/e4000_ektachrome_100.pdf |
| Vision3 250D | H-1-5207 | RMS given only as curves (estimated here) | https://www.kodak.com/content/pdfs/motion/KODAK-VISION3-250D-5207-7207-technical-information.pdf |

Print Grain Index is not RMS granularity. RMS values for PGI-rated stocks are estimates scaled from Portra 400 (PGI 37).

## Kodak Super 8 (researched 2026-12-25)

Kodak's product page links the current sheets: https://www.kodak.com/en/motion/page/super-8-films/
Kodak's chart graphics could not be read directly. Curve and grain numbers come from a third party's
digitisation of July 2015 sheets (github.com/adamveld12/iris, pull requests 31, 40, 41, 44). Not verified here.

Curve and grain figures were traced from Kodak charts by github.com/adamveld12/iris
(tools/lutgen/data, with the PDFs). Editions: 50D, 200T, 500T, Tri-X July 2015; 100D September 2018.
Newer editions exist. The 500T chart was compared by eye and matches; others were only spot-checked.

| Stock | Gamma R/G/B (per log10 H) | Sigma D R/G/B at mid grey |
| --- | --- | --- |
| 50D | .48/.58/.55 | .0046/.0044/.0092 |
| 200T | .48/.56/.54 | .0059/.0067/.0146 |
| 500T | .47/.56/.54 | .0063/.0079/.0199 |
| Tri-X | 1.71 at mid grey | .0154 |
| 100D | 1.39/1.51/1.36 (stated per stop: .419/.455/.410) | .0213/.0159/.0279 |

Grain is checked at mid grey only; how it varies with exposure is not fitted to the sheets.
Exposure indexes (Kodak): Tri-X 200 daylight / 160 tungsten; 100D 100 daylight.
Estimates: dye cloud size, halation, spectral matrix, colour balance, tone curves. Frame width 5.79 mm.
