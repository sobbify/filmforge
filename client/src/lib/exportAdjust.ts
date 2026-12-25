/**
 * Pre-export adjustments on a finished frame: exposure and white balance.
 * Everything is computed in linear light. White balance is a Bradford chromatic
 * adaptation, and exposure has a soft highlight shoulder instead of a hard clip.
 */
export type Rgb = [number, number, number];
export type Adjustments = { exposure: number; temperature: number; tint: number; auto: Rgb | null };
export type AutoWhiteBalance =
  | { status: "corrected" | "neutral"; white: Rgb }
  | { status: "monochrome" | "unsure"; white: null };

const LUMA: Rgb = [0.2126, 0.7152, 0.0722];
const TO_LINEAR = Float32Array.from({ length: 256 }, (_, v) => {
  const c = v / 255;
  return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
});
const STEPS = 16384;
const TO_SRGB = Uint8ClampedArray.from({ length: STEPS + 1 }, (_, i) => {
  const c = i / STEPS;
  return Math.round(255 * (c <= 0.0031308 ? c * 12.92 : 1.055 * c ** (1 / 2.4) - 0.055));
});

/** Area-averages to a small grid, so film grain does not mislead the estimate. */
function shrink(image: ImageData, longSide: number) {
  const scale = Math.min(1, longSide / Math.max(image.width, image.height));
  const width = Math.max(1, Math.round(image.width * scale));
  const height = Math.max(1, Math.round(image.height * scale));
  const sum = new Float64Array(width * height * 3);
  const count = new Uint32Array(width * height);
  for (let y = 0; y < image.height; y++) {
    const row = Math.min(height - 1, Math.floor(y * height / image.height));
    for (let x = 0; x < image.width; x++) {
      const p = row * width + Math.min(width - 1, Math.floor(x * width / image.width));
      const i = (y * image.width + x) * 4;
      for (let c = 0; c < 3; c++) sum[p * 3 + c] += TO_LINEAR[image.data[i + c]];
      count[p]++;
    }
  }
  const rgb = Float32Array.from(sum, (v, i) => v / count[Math.floor(i / 3)]);
  return { width, height, rgb };
}

/** Scales a colour so its geometric mean is 1, leaving only the cast. */
function chroma([r, g, b]: Rgb): Rgb {
  const mean = Math.cbrt(r * g * b);
  return [r / mean, g / mean, b / mean];
}

/**
 * Estimates the colour of the light from three independent cues: bright areas
 * (shades of grey), colour changes at edges (grey edge) and pixels that are close
 * to neutral once the current estimate is removed. Where the cues disagree, the
 * correction is made weaker. A scene that really is dominated by one colour can
 * still be over-corrected, which is why this is opt-in and previewed.
 */
export function autoWhiteBalance(image: ImageData): AutoWhiteBalance {
  const { width, height, rgb } = shrink(image, 384);
  const usable = (p: number) => {
    const max = Math.max(rgb[p * 3], rgb[p * 3 + 1], rgb[p * 3 + 2]);
    return max > 0.01 && max < 0.95; // too dark is noise, too bright is clipped
  };
  const shades: Rgb = [0, 0, 0], edges: Rgb = [0, 0, 0];
  let used = 0, coloured = 0;
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const p = y * width + x;
      if (!usable(p)) continue;
      used++;
      const r = rgb[p * 3], g = rgb[p * 3 + 1], b = rgb[p * 3 + 2];
      if (Math.max(r, g, b) - Math.min(r, g, b) > 0.04 * Math.max(r, g, b)) coloured++;
      for (let c = 0; c < 3; c++) {
        shades[c] += rgb[p * 3 + c] ** 6;
        if (x + 1 < width && y + 1 < height && usable(p + 1) && usable(p + width)) {
          edges[c] += Math.hypot(rgb[(p + 1) * 3 + c] - rgb[p * 3 + c], rgb[(p + width) * 3 + c] - rgb[p * 3 + c]) ** 6;
        }
      }
    }
  }
  if (used < 16) return { status: "unsure", white: null };
  if (coloured < used * 0.01) return { status: "monochrome", white: null };

  const root = (v: Rgb) => chroma(v.map(c => Math.max(c, 1e-30) ** (1 / 6)) as Rgb);
  const cues: { white: Rgb; weight: number }[] = [{ white: root(shades), weight: 1 }];
  if (edges.every(v => v > 0)) cues.push({ white: root(edges), weight: 1 });

  let near: Rgb = cues[0].white, share = 0;
  for (const limit of [0.45, 0.35, 0.27, 0.2, 0.16]) {
    const total: Rgb = [0, 0, 0];
    let weight = 0, hits = 0;
    for (let p = 0; p < width * height; p++) {
      if (!usable(p)) continue;
      const r = rgb[p * 3] / near[0], g = rgb[p * 3 + 1] / near[1], b = rgb[p * 3 + 2] / near[2];
      const spread = (Math.max(r, g, b) - Math.min(r, g, b)) / Math.max(r, g, b);
      if (spread >= limit) continue;
      const w = (1 - spread / limit) * Math.sqrt(Math.max(rgb[p * 3], rgb[p * 3 + 1], rgb[p * 3 + 2]));
      for (let c = 0; c < 3; c++) total[c] += rgb[p * 3 + c] * w;
      weight += w; hits++;
    }
    if (hits < used * 0.005) break;
    near = chroma(total.map(v => v / weight) as Rgb);
    share = hits / used;
  }
  if (share > 0) cues.push({ white: near, weight: 1 + 3 * Math.min(1, share / 0.2) });

  const weights = cues.reduce((sum, cue) => sum + cue.weight, 0);
  const logs = [0, 1, 2].map(c => cues.reduce((sum, cue) => sum + cue.weight * Math.log(cue.white[c]), 0) / weights);
  const disagreement = Math.sqrt(cues.reduce((sum, cue) =>
    sum + cue.weight * logs.reduce((d, v, c) => d + (Math.log(cue.white[c]) - v) ** 2, 0), 0) / weights);
  const strength = Math.max(0.35, Math.min(0.95, 1.05 - disagreement * 1.6));
  const limit = Math.log(1.8);
  const white = chroma(logs.map(v => Math.exp(Math.max(-limit, Math.min(limit, v * strength)))) as Rgb);
  const cast = Math.max(...white.map(v => Math.abs(Math.log(v))));
  return { status: cast < 0.025 ? "neutral" : "corrected", white };
}

type Matrix = number[][];
const smooth = (x: number) => { const t = Math.max(0, Math.min(1, x)); return t * t * (3 - 2 * t); };
const multiply = (a: Matrix, b: Matrix) => a.map(row => b[0].map((_, c) => row.reduce((s, v, k) => s + v * b[k][c], 0)));
const RGB_TO_XYZ = [[0.4124564, 0.3575761, 0.1804375], [0.2126729, 0.7151522, 0.072175], [0.0193339, 0.119192, 0.9503041]];
const XYZ_TO_RGB = [[3.2404542, -1.5371385, -0.4985314], [-0.969266, 1.8760108, 0.041556], [0.0556434, -0.2040259, 1.0572252]];
const BRADFORD = [[0.8951, 0.2664, -0.1614], [-0.7502, 1.7135, 0.0367], [0.0389, -0.0685, 1.0296]];
const BRADFORD_INVERSE = [[0.9869929, -0.1470543, 0.1599627], [0.4323053, 0.5183603, 0.0492912], [-0.0085287, 0.0400428, 0.9684867]];

/** The linear-RGB matrix that makes light of colour `white` come out neutral. */
function adaptation(white: Rgb): Matrix {
  const toCone = multiply(BRADFORD, RGB_TO_XYZ);
  const from = multiply(toCone, white.map(v => [v]));
  const to = multiply(toCone, [[1], [1], [1]]);
  const gains = [0, 1, 2].map(r => [0, 1, 2].map(c => (r === c ? to[r][0] / from[r][0] : 0)));
  const matrix = multiply(XYZ_TO_RGB, multiply(BRADFORD_INVERSE, multiply(gains, toCone)));
  // Keep a mid grey at the same brightness; exposure is a separate control.
  const grey = matrix.reduce((sum, row, r) => sum + LUMA[r] * (row[0] + row[1] + row[2]), 0);
  return matrix.map(row => row.map(v => v / grey));
}

/** Returns an adjusted copy, or the image itself when there is nothing to change. */
export function adjust(image: ImageData, { exposure, temperature, tint, auto }: Adjustments): ImageData {
  if (!exposure && !temperature && !tint && !auto) return image;
  // Positive temperature is warmer and positive tint is more magenta.
  const manual: Rgb = [2 ** (-temperature / 100 * 0.35), 2 ** (tint / 100 * 0.25), 2 ** (temperature / 100 * 0.35)];
  const white = manual.map((v, c) => v * (auto?.[c] ?? 1)) as Rgb;
  const gain = 2 ** exposure;
  const m = adaptation(white).map(row => row.map(v => v * gain));
  // Highlights above the knee are compressed so the brightest possible value lands on 1.
  const peak = Math.max(1, gain, ...m.map(row => row.reduce((s, v) => s + Math.max(0, v), 0)));
  const knee = 0.8;
  const curve = peak > 1.0001 ? 1 / (1 - knee) - 1 / (peak - knee) : 0;

  const out = new ImageData(image.width, image.height);
  const src = image.data, dst = out.data;
  for (let i = 0; i < src.length; i += 4) {
    const r = TO_LINEAR[src[i]], g = TO_LINEAR[src[i + 1]], b = TO_LINEAR[src[i + 2]];
    let nr = m[0][0] * r + m[0][1] * g + m[0][2] * b;
    let ng = m[1][0] * r + m[1][1] * g + m[1][2] * b;
    let nb = m[2][0] * r + m[2][1] * g + m[2][2] * b;
    // A pale highlight with a clipped channel has lost its true colour, so white
    // balance is faded out there; otherwise a warm light source turns cyan.
    const top = Math.max(r, g, b), floor = Math.min(r, g, b);
    if (top > 0.82 && floor > 0.2) {
      const keep = smooth((top - 0.82) / 0.16) * smooth((floor - 0.2) / 0.3);
      nr += (r * gain - nr) * keep;
      ng += (g * gain - ng) * keep;
      nb += (b * gain - nb) * keep;
    }
    const max = Math.max(nr, ng, nb);
    if (curve && max > knee) {
      const scale = (knee + (max - knee) / (1 + (max - knee) * curve)) / max;
      nr *= scale; ng *= scale; nb *= scale;
    }
    dst[i] = TO_SRGB[Math.round(Math.max(0, Math.min(1, nr)) * STEPS)];
    dst[i + 1] = TO_SRGB[Math.round(Math.max(0, Math.min(1, ng)) * STEPS)];
    dst[i + 2] = TO_SRGB[Math.round(Math.max(0, Math.min(1, nb)) * STEPS)];
    dst[i + 3] = src[i + 3];
  }
  return out;
}
