/** Measures and draws what changed between two same-sized pipeline previews. */

/** Stage name (as reported by developFrame) to its preview. */
export type StagePreviews = Record<string, ImageData>;

export type Step = { id: string; label: string; about: string; before: ImageData; after: ImageData };

const STEPS = [
  { from: "Source frame", to: "Layer exposure", label: "Film response", about: "Colour sensitivity, lens falloff, the film's tone curve and the scan, including any push or pull." },
  { from: "Layer exposure", to: "Halation", label: "Scatter + halation", about: "Light spreading inside the emulsion and reflecting off the base." },
  // "Crystal density" looks the same as "Halation" by construction, so it has no step of its own.
  { from: "Halation", to: "DIR couplers", label: "DIR couplers", about: "Developing layers holding back their neighbours: saturation and edge sharpness." },
  { from: "DIR couplers", to: "Final scan", label: "Grain", about: "Crystal-by-chance granularity, plus the last rounding dither." },
];

export function stageSteps(stages: StagePreviews): Step[] {
  return STEPS.flatMap(s => stages[s.from] && stages[s.to]
    ? [{ id: s.to, label: s.label, about: s.about, before: stages[s.from], after: stages[s.to] }]
    : []);
}

const LINEAR = Float64Array.from({ length: 256 }, (_, i) => { const v = i / 255; return v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; });
const f = (t: number) => (t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16 / 116);

/** CIELAB (D65) of one sRGB pixel. */
export function lab(data: Uint8ClampedArray, i: number): [number, number, number] {
  const r = LINEAR[data[i]], g = LINEAR[data[i + 1]], b = LINEAR[data[i + 2]];
  const x = f((0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047);
  const y = f(0.2126 * r + 0.7152 * g + 0.0722 * b);
  const z = f((0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883);
  return [116 * y - 16, 500 * (x - y), 200 * (y - z)];
}

export type Metric = "colour" | "lightness";

export type Difference = {
  /** Per pixel: CIELAB distance (colour), or signed change in L* (lightness). */
  values: Float32Array;
  /** Mean size of the change. */
  mean: number;
  /** 99th percentile of the size, used for the automatic scale so single pixels don't set it. */
  high: number;
  /** Share of pixels changed by more than about one just-noticeable difference (2.3). */
  visible: number;
};

export function difference(before: ImageData, after: ImageData, metric: Metric): Difference {
  if (before.width !== after.width || before.height !== after.height) throw new Error("Stage previews must be the same size");
  const count = before.width * before.height, values = new Float32Array(count), sizes = new Float32Array(count);
  let sum = 0, visible = 0;
  for (let p = 0; p < count; p++) {
    const a = lab(before.data, p * 4), b = lab(after.data, p * 4);
    const value = metric === "colour" ? Math.hypot(b[0] - a[0], b[1] - a[1], b[2] - a[2]) : b[0] - a[0];
    values[p] = value;
    sizes[p] = Math.abs(value);
    sum += sizes[p];
    if (sizes[p] > 2.3) visible++;
  }
  sizes.sort();
  return { values, mean: sum / count, high: sizes[Math.floor((count - 1) * 0.99)], visible: visible / count };
}

type Stop = [number, number, number];
/** Black - purple - red - orange - pale yellow: brightness rises with the size of the change. */
export const HEAT: Stop[] = [[0, 0, 4], [66, 10, 104], [147, 38, 103], [221, 81, 58], [252, 165, 10], [252, 255, 164]];
/** Blue (darker) - near black (unchanged) - red (brighter). */
export const SIGNED: Stop[] = [[120, 200, 255], [30, 100, 210], [18, 18, 20], [205, 55, 40], [255, 190, 120]];

function ramp(stops: Stop[], t: number, out: Uint8ClampedArray, at: number) {
  const pos = Math.max(0, Math.min(1, t)) * (stops.length - 1), i = Math.min(stops.length - 2, pos | 0), k = pos - i;
  for (let c = 0; c < 3; c++) out[at + c] = stops[i][c] + (stops[i + 1][c] - stops[i][c]) * k;
  out[at + 3] = 255;
}

export function heatmap(diff: Difference, width: number, height: number, metric: Metric, max: number): ImageData {
  const out = new ImageData(width, height);
  for (let p = 0; p < diff.values.length; p++) {
    const t = diff.values[p] / (max || 1);
    if (metric === "colour") ramp(HEAT, t, out.data, p * 4);
    else ramp(SIGNED, 0.5 + t / 2, out.data, p * 4);
  }
  return out;
}
