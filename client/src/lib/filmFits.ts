// Generated. Colour and tone parameters fitted to renders from spektrafilm
// (https://github.com/andreavolpato/spektrafilm, GPL-3.0), which models each stock from
// published datasheet curves. No spektrafilm code or data is included here.
import type { FilmStock } from "./filmStocks";

type Fit = Pick<FilmStock, "balance" | "sensitivity" | "saturation" | "couplers" | "print" | "shadowTint" | "midTint" | "highlightTint"> & {
  curve: Pick<FilmStock["curve"], "centres" | "spread">;
};

export const FITS: Partial<Record<FilmStock["id"], Fit>> = {
  portra: { balance: [0.9697, 0.8464, 0.9452], sensitivity: [[0.9363, 0.2965, -0.2328], [-0.0633, 0.8802, 0.1831], [-0.0297, -0.25, 1.2797]],
    saturation: 0.9189, couplers: 0.0329, print: { contrast: 1.2286, knee: 0.3, black: 0.6324, white: 0.749 },
    curve: { centres: [-0.7315, -0.0333, 0.7315], spread: 0.2032 },
    shadowTint: [0.0011, 0.0016, 0.0027], midTint: [-0.0123, 0.0214, -0.0032], highlightTint: [-0.08, -0.0443, -0.0288] },
  portra160: { balance: [0.9684, 0.9249, 0.9485], sensitivity: [[0.8721, 0.3477, -0.2198], [-0.0255, 0.7904, 0.2351], [-0.0146, -0.25, 1.2646]],
    saturation: 0.9335, couplers: 0.0382, print: { contrast: 1.1789, knee: 0.3, black: 0.7179, white: 0.7421 },
    curve: { centres: [-0.637, -0.029, 0.637], spread: 0.1241 },
    shadowTint: [0.0006, 0.0012, 0.0022], midTint: [-0.0134, 0.0024, -0.0026], highlightTint: [-0.0776, -0.0449, 0.0027] },
  portra800: { balance: [0.9409, 0.8796, 0.9071], sensitivity: [[0.9764, 0.191, -0.1674], [-0.0331, 0.8983, 0.1348], [-0.0218, -0.1951, 1.2169]],
    saturation: 0.9415, couplers: 0.0557, print: { contrast: 0.9529, knee: 0.3, black: 0.9004, white: 0.915 },
    curve: { centres: [-0.4917, -0.0223, 0.4917], spread: 0.1642 },
    shadowTint: [0, 0.0009, 0.0019], midTint: [0.0037, 0.0099, -0.002], highlightTint: [-0.0492, -0.0176, -0.0044] },
  ektar: { balance: [0.9405, 0.9187, 0.9707], sensitivity: [[1.0142, 0.2246, -0.2388], [-0.0594, 0.8654, 0.194], [-0.0845, -0.2477, 1.3321]],
    saturation: 0.9047, couplers: 0.0382, print: { contrast: 1.2347, knee: 0.3, black: 0.5328, white: 0.7024 },
    curve: { centres: [-0.6358, -0.0375, 0.6358], spread: 0.12 },
    shadowTint: [0.0002, -0.0001, 0.0006], midTint: [-0.0009, 0.0038, -0.0057], highlightTint: [-0.0626, -0.0483, -0.0114] },
  gold: { balance: [0.9512, 0.8787, 0.913], sensitivity: [[1.0427, 0.165, -0.2077], [-0.0518, 0.8886, 0.1632], [-0.0456, -0.153, 1.1986]],
    saturation: 0.957, couplers: 0.0264, print: { contrast: 1.0265, knee: 0.3, black: 0.8609, white: 0.8895 },
    curve: { centres: [-0.4739, -0.0249, 0.449], spread: 0.1446 },
    shadowTint: [-0.0008, 0.0001, 0.0009], midTint: [0.0043, 0.0143, 0.0], highlightTint: [-0.0473, -0.0283, -0.0266] },
  ultramax: { balance: [0.9277, 0.9056, 0.9004], sensitivity: [[0.9639, 0.2031, -0.1671], [-0.0175, 0.8941, 0.1234], [-0.0181, -0.1873, 1.2054]],
    saturation: 0.9762, couplers: 0.0506, print: { contrast: 0.9768, knee: 0.3, black: 0.8933, white: 0.9531 },
    curve: { centres: [-0.4651, -0.0244, 0.4405], spread: 0.233 },
    shadowTint: [0, 0.0006, 0.0016], midTint: [0.006, 0.005, 0.0025], highlightTint: [-0.0435, -0.0214, -0.0073] },
  vision250d: { balance: [0.897, 0.9866, 0.9429], sensitivity: [[0.8946, 0.2695, -0.1641], [-0.0082, 0.9148, 0.0934], [-0.0202, -0.1597, 1.1798]],
    saturation: 0.9132, couplers: 0, print: { contrast: 0.8978, knee: 0.3, black: 0.7656, white: 1 },
    curve: { centres: [-0.4468, -0.0194, 0.4468], spread: 0.12 },
    shadowTint: [-0.0137, -0.0105, -0.011], midTint: [0.0237, -0.0147, -0.0254], highlightTint: [0.0263, 0.006, -0.08] },
  vision: { balance: [0.9263, 0.9471, 0.9292], sensitivity: [[0.7086, 0.4, -0.1086], [-0.0198, 0.9154, 0.1044], [-0.0255, -0.25, 1.2755]],
    saturation: 0.8788, couplers: 0, print: { contrast: 0.8944, knee: 0.3, black: 0.9903, white: 1 },
    curve: { centres: [-0.456, -0.0217, 0.456], spread: 0.12 },
    shadowTint: [-0.0049, -0.0006, -0.0017], midTint: [0.0148, -0.0079, -0.0217], highlightTint: [0.0303, 0.0107, -0.0799] },
  e100: { balance: [1.0166, 0.9959, 0.9489], sensitivity: [[0.8773, 0.2399, -0.1172], [0.0465, 0.884, 0.0695], [0.0084, -0.0121, 1.0037]],
    saturation: 0.9306, couplers: 0, print: { contrast: 0.9166, knee: 0.3, black: 0.0191, white: 0.8966 },
    curve: { centres: [-0.5065, 0, 0.4824], spread: 0.1783 },
    shadowTint: [-0.0089, -0.0127, -0.0123], midTint: [-0.0138, -0.0139, -0.023], highlightTint: [-0.0158, -0.0477, -0.0463] },
  provia: { balance: [0.9866, 0.966, 1.0012], sensitivity: [[0.9983, 0.111, -0.1093], [0.0619, 0.8694, 0.0687], [0.0084, 0.0463, 0.9453]],
    saturation: 0.9073, couplers: 0, print: { contrast: 1.0247, knee: 0.3001, black: 0.0016, white: 0.938 },
    curve: { centres: [-0.4494, 0, 0.428], spread: 0.1432 },
    shadowTint: [-0.0041, -0.0062, -0.0054], midTint: [0.0047, -0.0013, -0.0191], highlightTint: [-0.0256, -0.0322, -0.0325] },
};
