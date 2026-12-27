/**
 * FilmForge emulsion engine.
 *
 * Pipeline: decode to linear light -> layer exposure (spectral mix, stock cast,
 * reciprocity) -> emulsion scatter and base halation -> crystal-population
 * development -> DIR coupler effects -> granularity -> scan and print -> curves.
 *
 * Crystals are treated statistically: for each pixel we use the probability that
 * a crystal in each population absorbs enough photons to develop, which gives the
 * mean density, and grain is drawn from per-pixel crystal counts (filmCrystals.ts). The grain
 * microscope follows the same model one crystal and one photon count at a time.
 * All spatial sizes are in microns on a 36 mm frame, so the look does not change
 * with the pixel dimensions of the input.
 */
import { CLOUD_SIZE, clumpGain, coatingDensity, crystalNoise, imageProbability } from "./filmCrystals";
import { FILM_STOCKS, type FilmStock, type Triple } from "./filmStocks";

export { FILM_STOCKS };
export type { FilmStock, FilmStockId, FilmProcess, Triple } from "./filmStocks";

export type SimulationControls = {
  exposure: number;
  development: number;
  temperature: number;
  grain: number;
  /** How strongly dye clouds bunch into larger mottle; 0 = none, 1 = default. */
  clump?: number;
  /** 1 = the stock's own halation, 0 = perfect anti-halation backing. */
  halation: number;
  /** 1 = the stock's lens falloff, 0 = none. */
  lens?: number;
  /** Per-pixel crystal counting (default). Off uses the faster Gaussian noise approximation. */
  crystals?: boolean;
  /** Shutter time in seconds; only matters above one second (reciprocity failure). */
  shutter?: number;
  /** Meter the image and pick an EV; `exposure` then acts as compensation on top. */
  autoExposure?: boolean;
};
export type ToneCurve = { black: number; shadows: number; midtone: number; highlights: number; white: number };
export type DeveloperControls = {
  enabled: boolean;
  neighborhood: number;
  grainPopulation: number;
  grainScale: number;
  curves: { luma: ToneCurve; red: ToneCurve; green: ToneCurve; blue: ToneCurve };
};

const identityCurve: ToneCurve = { black: 0, shadows: 0.25, midtone: 0.5, highlights: 0.75, white: 1 };
export const DEFAULT_DEVELOPER_CONTROLS: DeveloperControls = {
  enabled: false, neighborhood: 0.25, grainPopulation: 8, grainScale: 1,
  curves: { luma: { ...identityCurve }, red: { ...identityCurve }, green: { ...identityCurve }, blue: { ...identityCurve } },
};
export const DEFAULT_CONTROLS: SimulationControls = { exposure: 0, development: 0, temperature: 0, grain: 1, clump: 1, halation: 1, lens: 1, crystals: true, shutter: 1 / 60 };

const FRAME_MICRONS = 36000;
const RMS_APERTURE_AREA = Math.PI * 24 * 24;
const MID_GREY = 0.18;
export const PHOTONS_TO_DEVELOP = 4;
const LUT_MIN = -5, LUT_MAX = 3.5, LUT_SIZE = 1024;
const LUT_SCALE = (LUT_SIZE - 1) / (LUT_MAX - LUT_MIN);

const clamp = (n: number, min = 0, max = 1) => (n < min ? min : n > max ? max : n);
const smooth = (t: number) => t * t * (3 - 2 * t);

/* ---------- colour transfer ---------- */

export const srgbToLinear = (v: number) => (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
export const linearToSrgb = (v: number) => (v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - 0.055);
const DECODE = Float32Array.from({ length: 256 }, (_, i) => srgbToLinear(i / 255));

/**
 * Clipped 8-bit highlights were brighter than 1.0 in the scene. Returns 0..1 for how likely a
 * pixel is clipped: direct exposure gets a little headroom back, the halation source much more.
 */
function clippedness(peak: number) {
  const t = clamp((peak - 0.8) / 0.2);
  return t * t * t;
}

/* ---------- deterministic noise ---------- */

export function hash(x: number, y: number, seed: number) {
  let n = (Math.imul(x, 374761393) + Math.imul(y, 668265263) + Math.imul(seed, 1442695041)) | 0;
  n = Math.imul(n ^ (n >>> 13), 1274126177);
  return ((n ^ (n >>> 16)) >>> 0) / 4294967296;
}

const NORMALS = (() => {
  const table = new Float32Array(4096);
  let cdf = 0, i = 0;
  for (let z = -5; z <= 5 && i < table.length; z += 0.0005) {
    cdf += Math.exp(-z * z / 2) * 0.0005 / Math.sqrt(2 * Math.PI);
    while (i < table.length && (i + 0.5) / table.length <= cdf) table[i++] = z;
  }
  while (i < table.length) table[i++] = 4;
  return table;
})();

/** A cheap fingerprint of the picture, so each frame gets its own grain and re-renders match. */
export function frameSeed(image: ImageData) {
  const { data } = image;
  const step = 4 * Math.max(1, Math.floor(data.length / 4 / 4096));
  let n = Math.imul(image.width, 31) + image.height;
  for (let i = 0; i < data.length; i += step) n = Math.imul(n ^ (data[i] | (data[i + 1] << 8) | (data[i + 2] << 16)), 16777619);
  return n | 0;
}

/* ---------- blur ---------- */

/** Separable Gaussian: exact kernel for small radii, three box passes for large ones. */
export function gaussianBlur(src: Float32Array, w: number, h: number, sigma: number): Float32Array {
  const out = Float32Array.from(src);
  if (sigma < 0.25) return out;
  const line = new Float32Array(Math.max(w, h));
  const pass = (radius: number, kernel: Float32Array | null) => {
    for (let axis = 0; axis < 2; axis++) {
      const len = axis ? h : w, count = axis ? w : h, stride = axis ? w : 1;
      for (let l = 0; l < count; l++) {
        const base = axis ? l : l * w;
        for (let i = 0; i < len; i++) line[i] = out[base + i * stride];
        const last = len - 1;
        if (kernel) {
          for (let i = 0; i < len; i++) {
            let sum = 0;
            for (let k = -radius; k <= radius; k++) {
              const j = i + k;
              sum += line[j < 0 ? 0 : j > last ? last : j] * kernel[k + radius];
            }
            out[base + i * stride] = sum;
          }
        } else {
          let sum = line[0] * (radius + 1);
          for (let k = 1; k <= radius; k++) sum += line[Math.min(k, last)];
          const norm = 1 / (2 * radius + 1);
          for (let i = 0; i < len; i++) {
            out[base + i * stride] = sum * norm;
            sum += line[Math.min(i + radius + 1, last)] - line[Math.max(i - radius, 0)];
          }
        }
      }
    }
  };
  if (sigma < 2.5) {
    const radius = Math.ceil(sigma * 3);
    const kernel = new Float32Array(radius * 2 + 1);
    let total = 0;
    for (let k = -radius; k <= radius; k++) total += kernel[k + radius] = Math.exp(-k * k / (2 * sigma * sigma));
    for (let k = 0; k < kernel.length; k++) kernel[k] /= total;
    pass(radius, kernel);
  } else {
    const radius = Math.max(1, Math.round((Math.sqrt(4 * sigma * sigma + 1) - 1) / 2));
    for (let i = 0; i < 3; i++) pass(radius, null);
  }
  return out;
}

/* ---------- characteristic curve ---------- */

/** P(Poisson(mean) >= k): the chance a crystal collects enough photons to form a latent image. */
function developProbability(mean: number, k = PHOTONS_TO_DEVELOP) {
  let term = Math.exp(-mean), cdf = term;
  for (let i = 1; i < k; i++) { term *= mean / i; cdf += term; }
  return clamp(1 - cdf);
}

export type EmulsionModel = {
  /** Net dye density above base for log10 exposure relative to mid grey. */
  density: Float32Array;
  /** Relative grain variance of the image-forming crystals. */
  variance: Float32Array;
  probabilities: Float32Array[];
  dmax: number;
  fog: number;
  weights: Triple;
  /** log10 exposure the development setting adds. */
  speedShift: number;
};

const GRAIN_AREA: Triple = [1.6, 1, 0.65];
/** log10 exposure gained per unit of extra development. */
const LOCKED_PUSH_SPEED = 0.12;
/** Speed gained by a negative per stop of development, in log10 exposure (a third of a stop). */
const NEGATIVE_PUSH_SPEED = 0.1;
/** Share of maximum density a slide loses per stop of extra first development. */
const REVERSAL_DMAX_LOSS = 0.08;
const STOP = Math.log10(2);

/** Binomial counts for dye clouds, Poisson (0) for silver. */
export const grainCoverage = (stock: FilmStock) => (stock.process === "bw" ? 0 : 1);

/** Developed share of each crystal population at one log exposure, over its log-normal size spread. */
function populationProbability(stock: FilmStock, p: number, logH: number) {
  const { centres, spread } = stock.curve;
  let sum = 0, weight = 0;
  for (let z = -3; z <= 3.001; z += 0.25) {
    const w = Math.exp(-z * z / 2);
    sum += w * developProbability(PHOTONS_TO_DEVELOP * Math.pow(10, logH - centres[p] + z * spread));
    weight += w;
  }
  return sum / weight;
}

/**
 * How development time moves the curve. One unit is one stop of push or pull: mid grey lands where
 * a stop more or less exposure would have put it at normal development.
 * Negatives gain a little speed and the rest as density and contrast. Slides gain mostly speed and
 * lose a little maximum density.
 */
function developmentResponse(stock: FilmStock, development: number) {
  const { weights, dmax } = stock.curve;
  const fog = 0.008 + 0.025 * Math.max(0, development);
  if (stock.locked) return { fog, speedShift: LOCKED_PUSH_SPEED * development, dmax: dmax * (1 + 0.2 * development) };
  if (!development) return { fog, speedShift: 0, dmax };
  const reversal = stock.process === "reversal";
  const developedAt = (logH: number, base: number) =>
    base + (1 - base) * weights.reduce((sum, w, p) => sum + w * populationProbability(stock, p, logH), 0);
  const normal = developedAt(development * STOP, 0.008);
  const target = dmax * (reversal ? 1 - normal : normal);
  if (!reversal) {
    const speedShift = NEGATIVE_PUSH_SPEED * development;
    return { fog, speedShift, dmax: target / developedAt(speedShift, fog) };
  }
  // Solve for the speed that puts mid grey on target once maximum density has moved.
  const pushedDmax = dmax * (1 - REVERSAL_DMAX_LOSS * development);
  let low = -1, high = 1;
  for (let i = 0; i < 30; i++) {
    const mid = (low + high) / 2;
    if (pushedDmax * (1 - developedAt(mid, fog)) > target) low = mid;
    else high = mid;
  }
  return { fog, speedShift: (low + high) / 2, dmax: pushedDmax };
}

export function buildEmulsion(stock: FilmStock, development = 0): EmulsionModel {
  const { weights } = stock.curve;
  const reversal = stock.process === "reversal";
  const { fog, speedShift, dmax } = developmentResponse(stock, development);

  const probabilities = [0, 1, 2].map(p => {
    const table = new Float32Array(LUT_SIZE);
    for (let i = 0; i < LUT_SIZE; i++) table[i] = populationProbability(stock, p, LUT_MIN + i / LUT_SCALE + speedShift);
    return table;
  });

  const density = new Float32Array(LUT_SIZE), variance = new Float32Array(LUT_SIZE);
  const coverage = grainCoverage(stock);
  for (let i = 0; i < LUT_SIZE; i++) {
    let a = 0, v = 0;
    for (let p = 0; p < 3; p++) {
      a += weights[p] * probabilities[p][i];
      const q = imageProbability({ probabilities, weights, dmax, fog }, p, i, stock.silverReversal);
      v += weights[p] * GRAIN_AREA[p] * q * (1 - coverage * q);
    }
    const developed = fog + (1 - fog) * a;
    density[i] = dmax * (reversal ? 1 - developed : developed);
    variance[i] = v;
  }
  return { density, variance, probabilities, dmax, fog, weights, speedShift };
}

export function lookup(table: Float32Array, logH: number) {
  const pos = clamp((logH - LUT_MIN) * LUT_SCALE, 0, LUT_SIZE - 1.001);
  const i = pos | 0;
  return table[i] + (table[i + 1] - table[i]) * (pos - i);
}

/** Table position the stock's RMS figure refers to: mid grey exposure, or a net density of 1. */
export function rmsIndex(stock: FilmStock, model: EmulsionModel) {
  const target = stock.rmsAtGrey ? lookup(model.density, 0) : 1;
  let best = 0;
  for (let i = 1; i < LUT_SIZE; i++) if (Math.abs(model.density[i] - target) < Math.abs(model.density[best] - target)) best = i;
  return best;
}

/** The coating of one layer, a property of the film: development changes which crystals develop, not how many there are. */
export function layerCoating(stock: FilmStock, standard: EmulsionModel, layer: number) {
  return coatingDensity(standard, stock.rms[layer], rmsIndex(stock, standard), grainCoverage(stock), stock.silverReversal);
}

/* ---------- scan and print ---------- */

// Unwanted absorptions of real dyes, seen by the scanner. Rows sum to 1.
const DYE_CROSSTALK: [Triple, Triple, Triple] = [[0.93, 0.05, 0.02], [0.08, 0.86, 0.06], [0.02, 0.12, 0.86]];

/** Positive output (linear) for a scanned negative/slide density, before colour finishing. */
export function makePrintCurve(stock: FilmStock, model: EmulsionModel) {
  const size = 2048, low = -0.6, high = model.dmax + 0.6;
  const table = new Float32Array(size);
  const { contrast, knee, black } = stock.print;
  const white = Math.max(knee + 0.02, stock.print.white ?? 1);
  const shoulder = (v: number) => (v <= knee ? v : knee + (white - knee) * (1 - Math.exp(-(v - knee) / (white - knee))));

  if (stock.process === "reversal") {
    // A slide is viewed directly: normalise transmission and set the viewing gamma so mid grey lands on mid grey.
    const t = (d: number) => Math.pow(10, -d);
    const tMin = t(lookup(model.density, -3.5)), tMax = t(lookup(model.density, 2.5));
    const atGrey = clamp((t(lookup(model.density, 0)) - tMin) / (tMax - tMin), 1e-4, 0.999);
    const gamma = Math.log(MID_GREY) / Math.log(atGrey);
    for (let i = 0; i < size; i++) {
      const d = low + (high - low) * i / (size - 1);
      table[i] = shoulder(Math.pow(clamp((t(d) - tMin) / (tMax - tMin), 0, 1.2), gamma));
    }
  } else {
    // Print the negative: exposure is recovered from density using the mid-scale slope,
    // so the film's own toe and shoulder survive into the print.
    const mid = lookup(model.density, 0);
    const gammaRef = lookup(model.density, 0.5) - lookup(model.density, -0.5);
    const base = MID_GREY * Math.pow(10, contrast * (lookup(model.density, -4) - mid) / gammaRef);
    const floor = base * black;
    for (let i = 0; i < size; i++) {
      const d = low + (high - low) * i / (size - 1);
      const linear = MID_GREY * Math.pow(10, contrast * (d - mid) / gammaRef);
      table[i] = shoulder(Math.max(0, (linear - floor) * MID_GREY / (MID_GREY - floor)));
    }
  }
  const scale = (size - 1) / (high - low);
  return (d: number) => {
    const pos = clamp((d - low) * scale, 0, size - 1.001);
    const i = pos | 0;
    return table[i] + (table[i + 1] - table[i]) * (pos - i);
  };
}

const PREVIEW_LONG_SIDE = 720;

function previewSize(width: number, height: number) {
  const scale = Math.min(1, PREVIEW_LONG_SIDE / Math.max(width, height));
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
}

function resizeForPreview(image: ImageData) {
  const size = previewSize(image.width, image.height);
  const preview = new ImageData(size.width, size.height);
  for (let y = 0; y < size.height; y++) {
    const sy = Math.min(image.height - 1, Math.floor((y + 0.5) * image.height / size.height));
    for (let x = 0; x < size.width; x++) {
      const sx = Math.min(image.width - 1, Math.floor((x + 0.5) * image.width / size.width));
      const sourceOffset = (sy * image.width + sx) * 4;
      preview.data.set(image.data.subarray(sourceOffset, sourceOffset + 4), (y * size.width + x) * 4);
    }
  }
  return preview;
}

function renderStagePreview(
  buffers: { exposure?: Float32Array[]; density?: Float32Array[] },
  width: number,
  height: number,
  stock: FilmStock,
  model: EmulsionModel,
  developer: DeveloperControls,
  standard: EmulsionModel,
) {
  const size = previewSize(width, height);
  const preview = new ImageData(size.width, size.height);
  const print = makePrintCurve(stock, standard); // same scanner set-up as the final scan
  const bw = stock.process === "bw";
  const toneR = developer.enabled ? makeToneCurve(developer.curves.red) : (value: number) => value;
  const toneG = developer.enabled ? makeToneCurve(developer.curves.green) : (value: number) => value;
  const toneB = developer.enabled ? makeToneCurve(developer.curves.blue) : (value: number) => value;
  const toneL = developer.enabled ? makeToneCurve(developer.curves.luma) : (value: number) => value;
  const densityAt = (layer: number, pixel: number) => {
    if (buffers.density) return buffers.density[layer][pixel];
    const exposure = buffers.exposure![layer][pixel];
    return lookup(model.density, Math.log10(Math.max(exposure, 1e-7) / MID_GREY));
  };

  for (let y = 0; y < size.height; y++) {
    const sy = Math.min(height - 1, Math.floor((y + 0.5) * height / size.height));
    for (let x = 0; x < size.width; x++) {
      const sx = Math.min(width - 1, Math.floor((x + 0.5) * width / size.width));
      const pixel = sy * width + sx;
      let r: number, g: number, b: number;
      if (bw) {
        r = g = b = print(densityAt(0, pixel));
      } else {
        const c = densityAt(0, pixel), mg = densityAt(1, pixel), yellow = densityAt(2, pixel);
        r = print(c * DYE_CROSSTALK[0][0] + mg * DYE_CROSSTALK[0][1] + yellow * DYE_CROSSTALK[0][2]);
        g = print(c * DYE_CROSSTALK[1][0] + mg * DYE_CROSSTALK[1][1] + yellow * DYE_CROSSTALK[1][2]);
        b = print(c * DYE_CROSSTALK[2][0] + mg * DYE_CROSSTALK[2][1] + yellow * DYE_CROSSTALK[2][2]);
        const luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        const shadow = 1 - smooth(clamp(luma / 0.2));
        const light = smooth(clamp((luma - 0.35) / 0.55));
        const mid = (1 - shadow) * (1 - light), tint = stock.midTint ?? [0, 0, 0];
        r = luma + (r - luma) * stock.saturation + stock.shadowTint[0] * shadow + stock.highlightTint[0] * light + tint[0] * mid;
        g = luma + (g - luma) * stock.saturation + stock.shadowTint[1] * shadow + stock.highlightTint[1] * light + tint[1] * mid;
        b = luma + (b - luma) * stock.saturation + stock.shadowTint[2] * shadow + stock.highlightTint[2] * light + tint[2] * mid;
      }
      let er = linearToSrgb(clamp(r)), eg = linearToSrgb(clamp(g)), eb = linearToSrgb(clamp(b));
      if (developer.enabled) {
        er = toneR(er); eg = toneG(eg); eb = toneB(eb);
        const luma = 0.2126 * er + 0.7152 * eg + 0.0722 * eb;
        const delta = toneL(luma) - luma;
        er = clamp(er + delta); eg = clamp(eg + delta); eb = clamp(eb + delta);
      }
      const offset = (y * size.width + x) * 4;
      preview.data[offset] = er * 255;
      preview.data[offset + 1] = eg * 255;
      preview.data[offset + 2] = eb * 255;
      preview.data[offset + 3] = 255;
    }
  }
  return preview;
}

/* ---------- tone curves ---------- */

/** Monotone cubic (Fritsch-Carlson) through the five points; a straight line stays a straight line. */
export function makeToneCurve(curve: ToneCurve) {
  const y = [curve.black, curve.shadows, curve.midtone, curve.highlights, curve.white].map(v => clamp(v));
  for (let i = 1; i < 5; i++) y[i] = Math.max(y[i], y[i - 1]);
  const slope = [0, 1, 2, 3].map(i => y[i + 1] - y[i]);
  const m = [slope[0], 0, 0, 0, slope[3]];
  for (let i = 1; i < 4; i++) m[i] = slope[i - 1] * slope[i] <= 0 ? 0 : (2 * slope[i - 1] * slope[i]) / (slope[i - 1] + slope[i]);
  return (value: number) => {
    const pos = clamp(value) * 4;
    const i = Math.min(3, pos | 0);
    const t = pos - i, t2 = t * t, t3 = t2 * t;
    return clamp((2 * t3 - 3 * t2 + 1) * y[i] + (t3 - 2 * t2 + t) * m[i] + (-2 * t3 + 3 * t2) * y[i + 1] + (t3 - t2) * m[i + 1]);
  };
}

export function applyToneCurve(value: number, curve: ToneCurve) {
  return makeToneCurve(curve)(value);
}

/* ---------- exposure ---------- */

/**
 * Auto EV. A dim frame containing bright light sources is treated as night and kept dark,
 * as film would record it. A dim frame without them is treated as underexposed and lifted.
 * Very bright frames are pulled back a little. Film speed plays no part: exposure here is
 * relative to each stock's own box speed, as when a camera meter is set to match the film.
 */
export function autoExposure(source: ImageData): number {
  const { data, width, height } = source;
  const step = Math.max(1, Math.floor(Math.sqrt((width * height) / 200000)));
  const histogram = new Uint32Array(1024);
  let logSum = 0, count = 0;
  for (let y = 0; y < height; y += step) for (let x = 0; x < width; x += step) {
    const i = (y * width + x) * 4;
    const luma = 0.2126 * DECODE[data[i]] + 0.7152 * DECODE[data[i + 1]] + 0.0722 * DECODE[data[i + 2]];
    logSum += Math.log(luma + 0.002);
    histogram[(clamp(luma) * 1023) | 0]++;
    count++;
  }
  const average = Math.max(1e-4, Math.exp(logSum / count) - 0.002);
  let sceneEv: number;
  if (average > 0.35) {
    sceneEv = Math.max(-1, -0.5 * Math.log2(average / 0.35));
  } else if (average >= 0.12) {
    sceneEv = 0;
  } else {
    // Brightness that only the top 0.1% of pixels exceed.
    let above = 0, bin = 1023;
    while (bin > 0 && (above += histogram[bin]) <= count * 0.001) bin--;
    const peak = Math.max(0.01, bin / 1023);
    const night = smooth(clamp((peak - 0.5) / 0.3));
    const keepDark = Math.max(-2.5, Math.log2(average / 0.12));
    const lift = Math.max(0, Math.min(1.5, 0.7 * Math.log2(0.8 / peak)));
    // Fade the correction in below 0.12, so a slightly dimmer frame cannot jump by a stop.
    const dim = smooth(clamp((0.12 - average) / 0.08));
    // Dark frames are left close to how they were shot.
    sceneEv = Math.max(-0.3, Math.min(0.3, night * keepDark + (1 - night) * dim * lift));
  }
  // A sun or bright sky over deep shadows averages out to "normal", which burns out the sky.
  // Meter for the highlights there: both the bright and the dark end must be present.
  const quantile = (share: number) => {
    let seen = 0, bin = 0;
    while (bin < 1023 && (seen += histogram[bin]) < count * share) bin++;
    return bin / 1023;
  };
  const backlit = smooth(clamp((quantile(0.95) - 0.55) / 0.2)) * smooth(clamp((0.08 - quantile(0.25)) / 0.05));
  sceneEv = Math.min(sceneEv, sceneEv * (1 - backlit) - 2 * backlit);
  return Math.max(-2.5, Math.min(1.5, sceneEv));
}

/** Folds auto EV into the exposure value. */
export function resolveControls(source: ImageData, controls: SimulationControls): SimulationControls {
  if (!controls.autoExposure) return controls;
  return { ...controls, autoExposure: false, exposure: controls.exposure + autoExposure(source) };
}

/** Per-layer gains from exposure, stock cast, white balance and reciprocity failure. */
export function layerGains(stock: FilmStock, controls: SimulationControls): Triple {
  const ev = Math.pow(2, controls.exposure);
  const warm = controls.temperature;
  const seconds = Math.max(1, controls.shutter ?? 1);
  const wb: Triple = [Math.pow(2, warm), 1, Math.pow(2, -warm)]; // full warm roughly corrects a tungsten stock
  return [0, 1, 2].map(c => {
    // Layers fail reciprocity at slightly different rates, so long exposures shift colour.
    const p = stock.reciprocity - (stock.process === "bw" ? 0 : c * 0.012);
    return ev * stock.balance[c] * wb[c] * Math.pow(seconds, p - 1);
  }) as Triple;
}

/**
 * Scene light (linear RGB) as each layer of the film receives it, before lens falloff:
 * clipped highlights get their headroom back, then the sensitivity matrix and layer gains apply.
 * Writes into `out` and returns it. The renderer and the grain microscope both use this.
 */
export function sceneExposure(stock: FilmStock, gains: Triple, r: number, g: number, b: number, out: Triple): Triple {
  const boost = 1 + stock.headroom * clippedness((Math.max(r, g, b) + Math.min(r, g, b)) / 2); // saturated neon keeps its hue
  r *= boost; g *= boost; b *= boost;
  for (let c = 0; c < 3; c++) {
    const s = stock.sensitivity[c];
    out[c] = (r * s[0] + g * s[1] + b * s[2]) * gains[c];
  }
  return out;
}

/** Fraction of light the lens delivers at pixel (x, y). */
export function lensTransmission(stock: FilmStock, controls: SimulationControls, x: number, y: number, w: number, h: number) {
  const falloff = (stock.vignette ?? 0) * Math.max(0, controls.lens ?? 1);
  if (falloff <= 0) return 1;
  // Measured against the long side, so the falloff does not depend on pixel dimensions.
  const half = 0.625 * Math.max(w, h), dx = x + 0.5 - w / 2, dy = y + 0.5 - h / 2;
  return 1 / (1 + falloff * (dx * dx + dy * dy) / (half * half)) ** 2;
}

export function makePlaceholder(width = 900, height = 620): ImageData {
  const data = new Uint8ClampedArray(width * height * 4);
  for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
    const u = x / width, v = y / height;
    const glow = Math.exp(-(((u - 0.62) ** 2) / 0.12 + ((v - 0.36) ** 2) / 0.18));
    const shadow = Math.exp(-(((u - 0.18) ** 2) / 0.1 + ((v - 0.78) ** 2) / 0.08));
    const lamp = Math.exp(-(((u - 0.66) * width) ** 2 + ((v - 0.34) * height) ** 2) / (width * 0.012) ** 2);
    const sky = 0.12 + 0.42 * (1 - v) + glow * 0.18 + lamp;
    const i = (y * width + x) * 4;
    data[i] = clamp(sky + glow * 0.22 + shadow * 0.12) * 255;
    data[i + 1] = clamp(sky * 0.78 + glow * 0.12 + shadow * 0.08 + lamp * 0.2) * 255;
    data[i + 2] = clamp(sky * 0.7 + glow * 0.1 + shadow * 0.05 + lamp * 0.25) * 255;
    data[i + 3] = 255;
  }
  return new ImageData(data, width, height);
}

/* ---------- development ---------- */

export function developFrame(
  source: ImageData,
  stock: FilmStock,
  controls: SimulationControls,
  developer: DeveloperControls = DEFAULT_DEVELOPER_CONTROLS,
  onProgress?: (progress: number, stage: string, preview: ImageData) => void,
): ImageData {
  const { data, width: w, height: h } = source;
  const total = w * h;
  const dev = developer.enabled ? developer : DEFAULT_DEVELOPER_CONTROLS;
  const pitch = (stock.frame ?? FRAME_MICRONS) / Math.max(w, h);
  const spatial = clamp(dev.neighborhood) / 0.25; // 1 at the default setting
  const bw = stock.process === "bw";
  const layers = bw ? 1 : 3;
  const report = (p: number, stage: string, makePreview: () => ImageData) => {
    if (onProgress) onProgress(p, stage, makePreview());
  };
  report(0, "Source frame", () => resizeForPreview(source));
  const model = buildEmulsion(stock, controls.development);

  // The unpushed emulsion: it fixes the coating and the scanner set-up.
  const standard = controls.development ? buildEmulsion(stock) : model;

  // 1. Layer exposure in linear light.
  const gains = layerGains(stock, resolveControls(source, controls));
  const exposure: Float32Array[] = Array.from({ length: layers }, () => new Float32Array(total));
  const lightSource = new Float32Array(total); // extra energy that only shows up as halation
  const layered: Triple = [0, 0, 0];
  for (let p = 0; p < total; p++) {
    const r = DECODE[data[p * 4]], g = DECODE[data[p * 4 + 1]], b = DECODE[data[p * 4 + 2]];
    lightSource[p] = 1 + 5 * clippedness(Math.max(r, g, b));
    sceneExposure(stock, gains, r, g, b, layered);
    const fall = lensTransmission(stock, controls, p % w, (p / w) | 0, w, h);
    for (let c = 0; c < layers; c++) {
      exposure[c][p] = layered[c];
      exposure[c][p] *= fall;
    }
  }
  report(0.1, "Layer exposure", () => renderStagePreview({ exposure }, w, h, stock, model, dev, standard));

  // 2. Scatter inside the emulsion, then light reflected off the base (halation).
  for (let c = 0; c < layers; c++) exposure[c] = gaussianBlur(exposure[c], w, h, (stock.scatter[c] * spatial) / pitch);
  const halation = stock.halation * Math.max(0, controls.halation);
  if (halation > 0) {
    // What reaches the base is mostly the long wavelengths.
    const through = new Float32Array(total);
    for (let p = 0; p < total; p++) {
      const light = bw ? exposure[0][p] : exposure[0][p] * 0.65 + exposure[1][p] * 0.3 + exposure[2][p] * 0.05;
      through[p] = light * lightSource[p];
    }
    const halo = new Float32Array(total);
    for (const [microns, weight] of [[70, 0.5], [200, 0.35], [560, 0.15]] as const) {
      const spread = gaussianBlur(through, w, h, microns / pitch);
      for (let p = 0; p < total; p++) halo[p] += spread[p] * weight;
    }
    for (let c = 0; c < layers; c++) {
      const amount = halation * stock.halationRoute[c];
      // Dividing by (1 + amount) keeps a flat grey field unchanged, as a scanner's balance would.
      for (let p = 0; p < total; p++) exposure[c][p] = (exposure[c][p] + halo[p] * amount) / (1 + amount);
    }
  }
  report(0.35, "Halation", () => renderStagePreview({ exposure }, w, h, stock, model, dev, standard));

  // 3. Development of the crystal populations.
  const logs = exposure; // reuse the buffers for log exposure
  const density = Array.from({ length: layers }, () => new Float32Array(total));
  for (let c = 0; c < layers; c++) {
    for (let p = 0; p < total; p++) {
      const logH = Math.log10(Math.max(exposure[c][p], 1e-7) / MID_GREY);
      logs[c][p] = logH;
      density[c][p] = lookup(model.density, logH);
    }
  }
  report(0.5, "Crystal density", () => renderStagePreview({ density }, w, h, stock, model, dev, standard));

  // 4. DIR couplers: developing layers restrain their neighbours (saturation) and their surroundings (acutance).
  if (spatial > 0 && (stock.couplers > 0 || stock.adjacency > 0)) {
    const diffused = density.map(d => gaussianBlur(d, w, h, (25 * spatial) / pitch));
    const edge = density.map(d => gaussianBlur(d, w, h, Math.max(0.7, (18 * spatial) / pitch)));
    const strength = stock.couplers * Math.min(1.5, spatial);
    for (let p = 0; p < total; p++) {
      for (let c = 0; c < layers; c++) {
        const own = density[c][p];
        let value = own + stock.adjacency * Math.min(1.5, spatial) * (own - edge[c][p]);
        if (layers === 3) value += strength * (own - (diffused[(c + 1) % 3][p] + diffused[(c + 2) % 3][p]) / 2);
        // Write after all layers are read: only `edge` and `diffused` cross layers.
        density[c][p] = clamp(value, 0, model.dmax * 1.15);
      }
    }
  }
  report(0.65, "DIR couplers", () => renderStagePreview({ density }, w, h, stock, model, dev, standard));

  // 5. Granularity: binomial crystal statistics, scaled to the stock's RMS figure and correlated by cloud size.
  const population = clamp(dev.grainPopulation, 4, 24);
  const cloud = stock.cloud * Math.max(0.25, dev.grainScale);
  const grainArea = pitch * pitch + 4 * Math.PI * (cloud / 2) ** 2;
  const graininess = 1 + 0.15 * controls.development; // pushed film is grainier
  const amount = Math.max(0, controls.grain) * Math.sqrt(8 / population) * graininess;
  if (amount > 0 && (controls.crystals ?? true)) {
    // Crystal noise already scales with dmax, so take that out before applying `graininess`.
    const strength = Math.max(0, controls.grain) * graininess * (standard.dmax / model.dmax);
    const sigma = cloud / 2; // microns, medium population
    const clumpSigma = 2.5 * cloud;
    const k = 0.6 * Math.max(0, controls.clump ?? 1);
    const usable = (um: number) => (um / pitch >= 0.25 ? um : 0); // gaussianBlur skips smaller radii
    const seed = frameSeed(source);
    const coverage = grainCoverage(stock);
    // In either reversal process, more image-forming crystals means less negative-equivalent density.
    const sign = stock.process === "reversal" || stock.silverReversal ? -1 : 1;
    for (let c = 0; c < layers; c++) {
      const coating = layerCoating(stock, standard, c) * (population / 8);
      const log = logs[c];
      const position = (p: number) => (clamp((log[p] - LUT_MIN) * LUT_SCALE, 0, LUT_SIZE - 1) + 0.5) | 0;
      const grain = new Float32Array(total);
      // Each population has its own cloud size, so texture changes with tone.
      for (let size = 0; size < 3; size++) {
        const own = sigma * CLOUD_SIZE[size];
        let field = crystalNoise(model, coating, position,
          w, h, pitch, (seed + 1009 + c * 7919 + stock.speed) | 0, hash, NORMALS, size, coverage, stock.silverReversal);
        field = gaussianBlur(field, w, h, own / pitch);
        const gain = clumpGain(0, usable(own), usable(clumpSigma), usable(clumpSigma) ? k : 0);
        for (let p = 0; p < total; p++) grain[p] += gain * field[p];
      }
      const mottle = k > 0 && usable(clumpSigma) ? gaussianBlur(grain, w, h, clumpSigma / pitch) : null;
      for (let p = 0; p < total; p++) density[c][p] += sign * strength * (grain[p] + (mottle ? k * mottle[p] : 0));
    }
  } else if (amount > 0) {
    const reference = standard.variance[rmsIndex(stock, standard)];
    const sigmaPixels = cloud / 2 / pitch;
    for (let c = 0; c < layers; c++) {
      const field = new Float32Array(total);
      for (let p = 0; p < total; p++) field[p] = NORMALS[(hash(p % w, (p / w) | 0, 1009 + c * 7919 + stock.speed) * 4096) | 0];
      if (sigmaPixels >= 0.25) {
        field.set(gaussianBlur(field, w, h, sigmaPixels));
        let sum = 0;
        for (let p = 0; p < total; p++) sum += field[p] * field[p];
        const norm = 1 / Math.sqrt(sum / total || 1);
        for (let p = 0; p < total; p++) field[p] *= norm;
      }
      const sigma = (stock.rms[c] / 1000) * Math.sqrt(RMS_APERTURE_AREA / grainArea) * amount;
      for (let p = 0; p < total; p++) {
        density[c][p] += field[p] * sigma * Math.sqrt(lookup(model.variance, logs[c][p]) / reference);
      }
    }
  }
  report(0.8, "Grain", () => renderStagePreview({ density }, w, h, stock, model, dev, standard));

  // 6. Scan, print, colour finishing and optional curves.
  // The scanner stays set up for normal development, so pushing and pulling show in the result.
  const print = makePrintCurve(stock, standard);
  const toneR = makeToneCurve(dev.curves.red), toneG = makeToneCurve(dev.curves.green), toneB = makeToneCurve(dev.curves.blue);
  const toneL = makeToneCurve(dev.curves.luma);
  const curveLut = (fn: (v: number) => number) => Float32Array.from({ length: 1025 }, (_, i) => fn(i / 1024));
  const lutR = curveLut(toneR), lutG = curveLut(toneG), lutB = curveLut(toneB), lutL = curveLut(toneL);
  const at = (lut: Float32Array, v: number) => lut[(clamp(v) * 1024 + 0.5) | 0];
  const encode = Float32Array.from({ length: 4097 }, (_, i) => linearToSrgb(i / 4096));
  const m = DYE_CROSSTALK;
  const out = new ImageData(w, h);
  for (let p = 0; p < total; p++) {
    let r: number, g: number, b: number;
    if (bw) {
      r = g = b = print(density[0][p]);
    } else {
      const c = density[0][p], mg = density[1][p], y = density[2][p];
      r = print(c * m[0][0] + mg * m[0][1] + y * m[0][2]);
      g = print(c * m[1][0] + mg * m[1][1] + y * m[1][2]);
      b = print(c * m[2][0] + mg * m[2][1] + y * m[2][2]);
      const luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
      const shadow = 1 - smooth(clamp(luma / 0.2));
      const light = smooth(clamp((luma - 0.35) / 0.55));
      const mid = (1 - shadow) * (1 - light), tint = stock.midTint ?? [0, 0, 0];
      r = luma + (r - luma) * stock.saturation + stock.shadowTint[0] * shadow + stock.highlightTint[0] * light + tint[0] * mid;
      g = luma + (g - luma) * stock.saturation + stock.shadowTint[1] * shadow + stock.highlightTint[1] * light + tint[1] * mid;
      b = luma + (b - luma) * stock.saturation + stock.shadowTint[2] * shadow + stock.highlightTint[2] * light + tint[2] * mid;
    }
    let er = encode[(clamp(r) * 4096 + 0.5) | 0], eg = encode[(clamp(g) * 4096 + 0.5) | 0], eb = encode[(clamp(b) * 4096 + 0.5) | 0];
    if (developer.enabled) {
      er = at(lutR, er); eg = at(lutG, eg); eb = at(lutB, eb);
      const luma = 0.2126 * er + 0.7152 * eg + 0.0722 * eb;
      const delta = at(lutL, luma) - luma;
      er = clamp(er + delta); eg = clamp(eg + delta); eb = clamp(eb + delta);
    }
    const dither = hash(p % w, (p / w) | 0, 77) - 0.5; // avoids banding in smooth gradients
    out.data[p * 4] = er * 255 + dither;
    out.data[p * 4 + 1] = eg * 255 + dither;
    out.data[p * 4 + 2] = eb * 255 + dither;
    out.data[p * 4 + 3] = 255;
  }
  report(1, "Final scan", () => resizeForPreview(out));
  return out;
}
