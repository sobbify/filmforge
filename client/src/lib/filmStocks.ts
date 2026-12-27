// Film stock parameter sets. These are hand-tuned approximations informed by
// public datasheets and descriptions, not measured emulsion calibrations.

import { FITS } from "./filmFits";

export type FilmStockId = "liminal" | "warmth" | "redscale" | "impossible" | "vision" | "noir" | "portra" | "ektar" | "gold" | "provia"
  | "portra160" | "portra800" | "ultramax" | "vision250d" | "e100";
export type FilmProcess = "negative" | "bw" | "reversal";
export type Triple = [number, number, number];

export type FilmStock = {
  id: FilmStockId;
  name: string;
  descriptor: string;
  process: FilmProcess;
  speed: number;
  /** Colour cast left after scanning a normally white-balanced scene (R, G, B layer gain). */
  balance: Triple;
  /** Scene RGB -> layer exposure. Each row sums to 1 so neutrals stay neutral. B&W uses row 0. */
  sensitivity: [Triple, Triple, Triple];
  /** How far clipped near-white lights in a JPEG are pushed back above display white. */
  headroom: number;
  /** Fraction of light returned by the base, and how much of it reaches each layer. */
  halation: number;
  halationRoute: Triple;
  /** RMS granularity (density x 1000, 48 micron aperture) per layer, near net density 1. */
  rms: Triple;
  /** Dye cloud / silver clump radius in microns. */
  cloud: number;
  /** Width of the camera frame in microns (long side); omit for 35 mm still film. */
  frame?: number;
  /**
   * Black & white reversal: the image silver comes from the crystals that were NOT exposed, so
   * grain follows that population. Tone is still computed as a negative-equivalent density.
   */
  silverReversal?: boolean;
  /**
   * Keeps this stock's original development response, so its tone and colour stay as tuned at
   * every development setting. Grain uses the same model as the other stocks. Set for Liminal 640T.
   */
  locked?: boolean;
  /** Crystal shape drawn by the grain microscope; tabular = flat T-grains. */
  habit?: "tabular" | "cubic";
  /** True when rms is quoted at mid grey exposure, not at a density of 1. */
  rmsAtGrey?: boolean;
  /** Emulsion light scatter (Gaussian sigma, microns) for the R, G, B layers. */
  scatter: Triple;
  /** Characteristic curve: fast, medium and slow crystal populations (log10 exposure around mid grey). */
  curve: { centres: Triple; weights: Triple; spread: number; dmax: number; dmin: number };
  /** Interimage (DIR coupler) strength and edge adjacency effect. */
  couplers: number;
  adjacency: number;
  print: { contrast: number; knee: number; black: number; /** Paper white as linear output; 1 if unset. */ white?: number };
  saturation: number;
  /** Additive linear tints for shadows and highlights. */
  shadowTint: Triple;
  highlightTint: Triple;
  /** Additive linear tint between the two, strongest around mid-tones. */
  midTint?: Triple;
  /** Start the export popup with auto white balance ticked. It can still be turned off there. */
  autoWhiteBalance?: boolean;
  /** Schwarzschild exponent, applied to exposures longer than one second. */
  reciprocity: number;
  /** Lens falloff before exposure; 0 or unset = none. Corners of a 3:4 frame get 1/(1+v)^2 of the light. */
  vignette?: number;
};

const NEG = { centres: [-0.95, -0.05, 0.9] as Triple, weights: [0.3, 0.36, 0.34] as Triple, spread: 0.3, dmax: 2.3, dmin: 0.1 };
const REV = { centres: [-0.42, 0, 0.4] as Triple, weights: [0.3, 0.4, 0.3] as Triple, spread: 0.17, dmax: 3.3, dmin: 0.08 };

/** Lens falloff fitted on the Liminal references; used by Liminal only. */
const LENS = 1.47;

// Liminal was fitted to two AaronFilm renders (day and night); Impossible still uses the older night-only fit (see README).
const BASE_STOCKS: FilmStock[] = [
  { id: "liminal", name: "Liminal 640T", locked: true, autoWhiteBalance: true, descriptor: "Tungsten negative, no remjet", process: "negative", speed: 640,
    balance: [0.71, 1.74, 3.85], sensitivity: [[0.99, 0, 0.01], [0.05, 0.95, 0], [0.01, 0.272, 0.718]],
    headroom: 6.0, vignette: LENS,
    halation: 0.4, halationRoute: [1, 0.3, 0.12], rms: [20, 19, 26], cloud: 9, scatter: [11, 8, 6],
    curve: { ...NEG }, couplers: 0.38, adjacency: 0.12, print: { contrast: 1.03, knee: 0.3, black: 0.995 },
    saturation: 1.17, shadowTint: [0, -0.0004, 0.001], midTint: [-0.005, 0.084, -0.1],
    highlightTint: [-0.048, -0.233, -0.288], reciprocity: 0.9 },
  // Liminal 640T with its colour mirrored (red and blue swapped). Physical properties are unchanged.
  { id: "warmth", name: "Warmth 640T", locked: true, autoWhiteBalance: true, descriptor: "Warm-biased 640T, no remjet", process: "negative", speed: 640,
    balance: [3.85, 1.74, 0.71], sensitivity: [[0.718, 0.272, 0.01], [0, 0.95, 0.05], [0.01, 0, 0.99]],
    headroom: 6.0, vignette: LENS,
    halation: 0.4, halationRoute: [1, 0.3, 0.12], rms: [20, 19, 26], cloud: 9, scatter: [11, 8, 6],
    curve: { ...NEG }, couplers: 0.38, adjacency: 0.12, print: { contrast: 1.03, knee: 0.3, black: 0.995 },
    saturation: 1.17, shadowTint: [0.001, -0.0004, 0], midTint: [-0.1, 0.084, -0.005],
    highlightTint: [-0.288, -0.233, -0.048], reciprocity: 0.9 },
  // Fitted to one day and one night AaronFilm redscale render (see README).
  { id: "redscale", name: "Redscale 4700K", locked: true, descriptor: "Exposed through the base", process: "negative", speed: 50,
    balance: [1.08, 0.737, 0.0157], sensitivity: [[1, 0, 0], [0.14, 0.86, 0], [0.5, 0.49, 0.01]],
    headroom: 7.5, vignette: LENS,
    halation: 0.1, halationRoute: [1, 0.3, 0.12], rms: [20, 19, 26], cloud: 9, scatter: [11, 8, 6],
    curve: { ...NEG }, couplers: 0.2, adjacency: 0.12, print: { contrast: 0.8, knee: 0.74, black: 0.98 },
    saturation: 1.29, shadowTint: [0, 0, 0], midTint: [-0.076, -0.027, 0.045],
    highlightTint: [-0.3, 0.298, -0.1], reciprocity: 0.9 },
  { id: "impossible", name: "Impossible 640T", descriptor: "Red and blue sensitivity swapped", process: "negative", speed: 640,
    balance: [0.49, 1.12, 2.2], sensitivity: [[0.01, 0.08, 0.91], [0.05, 0.9, 0.05], [0.9, 0.09, 0.01]],
    headroom: 4,
    halation: 0.2, halationRoute: [1, 0.3, 0.12], rms: [15, 14, 19], cloud: 9, scatter: [11, 8, 6],
    curve: { ...NEG }, couplers: 0.3, adjacency: 0.12, print: { contrast: 1.14, knee: 0.68, black: 0.92 },
    saturation: 1.16, shadowTint: [0, 0.0004, 0.0018], highlightTint: [0, -0.24, -0.39], reciprocity: 0.9 },
  { id: "vision", name: "Vision3 500T", descriptor: "Cinematic tungsten negative", process: "negative", speed: 500,
    balance: [0.95, 0.997, 1.06], sensitivity: [[0.88, 0.11, 0.01], [0.07, 0.86, 0.07], [0.01, 0.1, 0.89]],
    headroom: 1,
    halation: 0.014, halationRoute: [1, 0.25, 0.03], rms: [10, 9, 14], cloud: 8, scatter: [10, 7, 5],
    curve: { ...NEG, centres: [-1.05, -0.05, 1.05], dmax: 2.3 }, couplers: 0.24, adjacency: 0.1,
    print: { contrast: 1.0, knee: 0.55, black: 0.65 }, saturation: 0.95,
    shadowTint: [0, 0.0015, 0.004], highlightTint: [0.008, 0.003, -0.005], reciprocity: 0.93 },
  { id: "noir", name: "Technoir BW", descriptor: "Panchromatic black & white", process: "bw", speed: 400,
    balance: [1, 1, 1], sensitivity: [[0.34, 0.45, 0.21], [0.34, 0.45, 0.21], [0.34, 0.45, 0.21]],
    headroom: 1,
    halation: 0.03, halationRoute: [1, 1, 1], rms: [17, 17, 17], cloud: 10, scatter: [8, 8, 8],
    curve: { ...NEG, centres: [-0.9, -0.05, 0.85] }, couplers: 0, adjacency: 0.22,
    print: { contrast: 1.28, knee: 0.66, black: 0.9 }, saturation: 0,
    shadowTint: [0, 0, 0], highlightTint: [0, 0, 0], reciprocity: 0.88 },
  { id: "portra", name: "Portra 400", descriptor: "Daylight color negative", process: "negative", speed: 400,
    balance: [1.015, 1, 0.985], sensitivity: [[0.89, 0.1, 0.01], [0.06, 0.88, 0.06], [0.01, 0.09, 0.9]],
    headroom: 1,
    halation: 0.007, halationRoute: [1, 0.25, 0.03], rms: [8, 7.5, 11], cloud: 7, scatter: [9, 6, 5],
    curve: { ...NEG, centres: [-1.1, -0.05, 1.1] }, couplers: 0.2, adjacency: 0.09,
    print: { contrast: 0.98, knee: 0.52, black: 0.6 }, saturation: 0.93,
    shadowTint: [0.001, 0.0015, 0.0025], highlightTint: [0.008, 0.003, -0.003], reciprocity: 0.95 },
  { id: "ektar", name: "Ektar 100", descriptor: "High-saturation daylight negative", process: "negative", speed: 100,
    balance: [1, 1, 1], sensitivity: [[0.95, 0.05, 0], [0.03, 0.94, 0.03], [0, 0.05, 0.95]],
    headroom: 1,
    halation: 0.005, halationRoute: [1, 0.25, 0.03], rms: [4.5, 4.2, 6], cloud: 5, scatter: [6, 4, 3],
    curve: { ...NEG, centres: [-0.85, -0.05, 0.85] }, couplers: 0.45, adjacency: 0.18,
    print: { contrast: 1.12, knee: 0.66, black: 0.8 }, saturation: 1.14,
    shadowTint: [0, 0, 0.001], highlightTint: [0.005, 0.002, -0.002], reciprocity: 0.95 },
  { id: "gold", name: "Gold 200", descriptor: "Warm saturated daylight negative", process: "negative", speed: 200,
    balance: [1.05, 1, 0.92], sensitivity: [[0.9, 0.09, 0.01], [0.06, 0.89, 0.05], [0.01, 0.08, 0.91]],
    headroom: 1,
    halation: 0.014, halationRoute: [1, 0.25, 0.03], rms: [9.5, 9, 13], cloud: 8, scatter: [10, 7, 5],
    curve: { ...NEG }, couplers: 0.3, adjacency: 0.12, print: { contrast: 1.07, knee: 0.6, black: 0.72 },
    saturation: 1.08, shadowTint: [0.002, 0.0015, 0], highlightTint: [0.016, 0.007, -0.009], reciprocity: 0.93 },
  { id: "provia", name: "Provia 100F", descriptor: "Vivid daylight color reversal", process: "reversal", speed: 100,
    balance: [0.995, 1, 1.012], sensitivity: [[0.94, 0.06, 0], [0.03, 0.94, 0.03], [0, 0.05, 0.95]],
    headroom: 1,
    halation: 0.003, halationRoute: [1, 0.25, 0.03], rms: [8, 8, 9], cloud: 5, scatter: [6, 4, 3],
    curve: { ...REV }, couplers: 0.28, adjacency: 0.14, print: { contrast: 1, knee: 0.75, black: 0 },
    saturation: 1.1, shadowTint: [0, 0, 0.001], highlightTint: [0, 0, 0.002], reciprocity: 0.98 },
  // Added from Kodak data sheets (see datasheet-notes.md). Grain follows the published figures;
  // colour and tone come from filmFits.ts.
  { id: "portra160", name: "Portra 160", descriptor: "Soft, fine-grain portrait negative", process: "negative", speed: 160,
    balance: [1.01, 1, 0.99], sensitivity: [[0.89, 0.1, 0.01], [0.06, 0.88, 0.06], [0.01, 0.09, 0.9]],
    headroom: 1, halation: 0.006, halationRoute: [1, 0.25, 0.03], rms: [6.2, 5.9, 8.6], cloud: 6, scatter: [8, 5, 4],
    curve: { ...NEG, centres: [-1.1, -0.05, 1.1] }, couplers: 0.18, adjacency: 0.09,
    print: { contrast: 0.95, knee: 0.5, black: 0.58 }, saturation: 0.88,
    shadowTint: [0.001, 0.0015, 0.0022], highlightTint: [0.008, 0.003, -0.003], reciprocity: 0.95 },
  { id: "portra800", name: "Portra 800", descriptor: "Fast portrait negative", process: "negative", speed: 800,
    balance: [1.02, 1, 0.97], sensitivity: [[0.89, 0.1, 0.01], [0.06, 0.88, 0.06], [0.01, 0.09, 0.9]],
    headroom: 1, halation: 0.01, halationRoute: [1, 0.25, 0.03], rms: [11, 10, 15], cloud: 9, scatter: [11, 8, 6],
    curve: { ...NEG, centres: [-1.1, -0.05, 1.1] }, couplers: 0.24, adjacency: 0.1,
    print: { contrast: 1.03, knee: 0.55, black: 0.66 }, saturation: 0.98,
    shadowTint: [0.001, 0.001, 0.002], highlightTint: [0.01, 0.004, -0.005], reciprocity: 0.94 },
  { id: "ultramax", name: "UltraMax 400", descriptor: "Punchy consumer negative", process: "negative", speed: 400,
    balance: [1.03, 1, 0.95], sensitivity: [[0.91, 0.08, 0.01], [0.05, 0.9, 0.05], [0.01, 0.07, 0.92]],
    headroom: 1, halation: 0.014, halationRoute: [1, 0.25, 0.03], rms: [10, 9.6, 14], cloud: 8.5, scatter: [10, 7, 5],
    curve: { ...NEG }, couplers: 0.34, adjacency: 0.13,
    print: { contrast: 1.1, knee: 0.62, black: 0.76 }, saturation: 1.1,
    shadowTint: [0, 0.0015, 0.001], highlightTint: [0.012, 0.004, -0.007], reciprocity: 0.93 },
  { id: "vision250d", name: "Vision3 250D", descriptor: "Cinematic daylight negative", process: "negative", speed: 250,
    balance: [1.01, 1, 0.99], sensitivity: [[0.88, 0.11, 0.01], [0.07, 0.86, 0.07], [0.01, 0.1, 0.89]],
    headroom: 1, halation: 0.012, halationRoute: [1, 0.25, 0.03], rms: [7, 6.5, 10], cloud: 6.5, scatter: [9, 6, 5],
    curve: { ...NEG, centres: [-1.15, -0.05, 1.15] }, couplers: 0.24, adjacency: 0.1,
    print: { contrast: 0.98, knee: 0.52, black: 0.62 }, saturation: 0.95,
    shadowTint: [0, 0.0012, 0.003], highlightTint: [0.007, 0.003, -0.004], reciprocity: 0.94 },
  { id: "e100", name: "Ektachrome E100", descriptor: "Neutral daylight color reversal", process: "reversal", speed: 100,
    balance: [0.995, 1, 1.008], sensitivity: [[0.94, 0.06, 0], [0.03, 0.94, 0.03], [0, 0.05, 0.95]],
    headroom: 1, halation: 0.003, halationRoute: [1, 0.25, 0.03], rms: [8, 8, 9], cloud: 5, scatter: [6, 4, 3],
    curve: { ...REV, spread: 0.19 }, couplers: 0.22, adjacency: 0.12, print: { contrast: 1, knee: 0.75, black: 0 },
    saturation: 1.05, shadowTint: [0, 0, 0.001], highlightTint: [0, 0.001, 0.002], reciprocity: 0.98 },
];

/** Super 8 camera aperture width. */
const SUPER8 = 5790;
const base = (id: string) => BASE_STOCKS.find(stock => stock.id === id)!;

/*
 * Kodak Super 8 stocks. Sources and confidence are listed in datasheet-notes.md.
 * rms values are calibrated, not datasheet figures: they were set so that grain in the output,
 * relative to output contrast at mid grey, matches sheet sigma D / sheet gamma.
 */
const SUPER8_STOCKS: FilmStock[] = [
  { ...base("vision250d"), id: "s8-50d", name: "Super 8 50D (7203)", descriptor: "Kodak Vision3 daylight negative", speed: 50,
    frame: SUPER8, rms: [9.6, 7.9, 17.4], rmsAtGrey: true, cloud: 6 },
  { ...base("vision"), id: "s8-200t", name: "Super 8 200T (7213)", descriptor: "Kodak Vision3 tungsten negative", speed: 200,
    frame: SUPER8, rms: [12.5, 12.2, 28.6], rmsAtGrey: true, cloud: 7 },
  { ...base("vision"), id: "s8-500t", name: "Super 8 500T (7219)", descriptor: "Kodak Vision3 tungsten negative", speed: 500,
    frame: SUPER8, rms: [13.7, 14.4, 41.0], rmsAtGrey: true, cloud: 8 },
  { ...base("noir"), id: "s8-trix", name: "Super 8 Tri-X (7266)", silverReversal: true, descriptor: "Kodak black & white reversal", speed: 200,
    frame: SUPER8, rms: [8.5, 8.5, 8.5], rmsAtGrey: true },
  { ...base("e100"), id: "s8-100d", name: "Super 8 Ektachrome 100D (7294)", descriptor: "Kodak daylight color reversal", speed: 100,
    frame: SUPER8, saturation: 1.12, rms: [44.5, 33.2, 64.8], rmsAtGrey: true },
];

/** Stocks made with flat tabular grains (Kodak T-Grain family); the rest are drawn as cubic/irregular. */
const TABULAR = /^(portra|ektar|vision|s8-(50d|200t|500t))/;

export const FILM_STOCKS: FilmStock[] = [...BASE_STOCKS, ...SUPER8_STOCKS].map(stock => {
  const fit = FITS[stock.id];
  const habit = TABULAR.test(stock.id) ? "tabular" as const : "cubic" as const;
  return fit ? { ...stock, habit, ...fit, curve: { ...stock.curve, ...fit.curve } } : { ...stock, habit };
});
