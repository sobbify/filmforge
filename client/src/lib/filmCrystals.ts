/**
 * Per-pixel silver halide statistics.
 *
 * Each layer is a coating of crystals in fast, medium and slow populations. A pixel covers a
 * known area of the 36 mm frame, so it holds a known number of crystals of each kind. Each one
 * develops with the probability set by the light the pixel received, so the developed count is a
 * binomial draw. Grain comes out of those counts: it is strongest at middle densities, coarser
 * in the fast population and finer as pixels cover more film.
 *
 * Colour film: couplers limit each site to one dye cloud, so counts are binomial and dye grain
 * falls off again toward maximum density. Black & white silver: crystals sit at random positions
 * with nothing to even them out, so developed counts are Poisson and granularity rises as the
 * square root of density (Nutting / Selwyn-Siedentopf).
 *
 * The coating density (crystals per square micron) is solved from the stock's RMS granularity,
 * so a 48 micron aperture reading of the result matches the figure in the stock definition.
 */

export const APERTURE_AREA = Math.PI * 24 * 24;
/** Relative projected area of fast, medium and slow crystals. */
const AREA = [1.6, 1, 0.65];
/** Relative dye cloud width of each population: fast crystals leave coarser grain. */
export const CLOUD_SIZE = AREA.map(Math.sqrt);
/** Gaussian equivalent of the 48 micron measuring aperture. */
const APERTURE_SIGMA = 12;

/**
 * Gain that keeps a clumped, resized grain field at the same aperture reading as a plain
 * cloud of sigma `reference`. The field is G(cloud) * (1 + k * G(clump)); all sigmas in microns.
 */
export function clumpGain(reference: number, cloud: number, clump: number, k: number) {
  const base = APERTURE_SIGMA ** 2, c = base + cloud ** 2;
  const power = 1 / c + (2 * k) / (c + clump ** 2 / 2) + (k * k) / (c + clump ** 2);
  return Math.sqrt(1 / (base + reference ** 2) / power);
}

export type CrystalEmulsion = {
  /** Development probability per population, as a function of the lookup position. */
  probabilities: Float32Array[];
  weights: readonly number[];
  dmax: number;
  fog: number;
};

/** One binomial(n, q) draw from a single uniform number (normal approximation for large counts). */
export function binomial(n: number, q: number, u: number, normal: number) {
  if (n <= 0 || q <= 0) return 0;
  if (q >= 1) return n;
  const flip = q > 0.5, p = flip ? 1 - q : q;
  let k: number;
  if (n * p < 10) {
    let term = Math.exp(n * Math.log1p(-p)), sum = term;
    for (k = 0; u > sum && k < n; k++) { term *= ((n - k) / (k + 1)) * (p / (1 - p)); sum += term; }
  } else {
    // The normal draw follows u, so both branches rise and fall together.
    k = Math.min(n, Math.max(0, Math.round(n * p + normal * Math.sqrt(n * p * (1 - p)))));
  }
  return flip ? n - k : k;
}

/** Poisson draw from one uniform number (normal approximation for large means). */
export function poisson(mean: number, u: number, normal: number) {
  if (mean >= 30) return Math.max(0, Math.round(mean + normal * Math.sqrt(mean)));
  let k = 0, term = Math.exp(-mean), sum = term;
  while (u > sum && k < 200) { term *= mean / ++k; sum += term; }
  return k;
}

/** Chance that a crystal of population `p` ends up as image at a table position. */
export function imageProbability(e: CrystalEmulsion, p: number, index: number, unexposed = false) {
  const q = e.fog + (1 - e.fog) * e.probabilities[p][index];
  return unexposed ? 1 - q : q;
}

/** Crystals per square micron (in medium-crystal units) that reproduce `rms` at table position `index`. */
export function coatingDensity(e: CrystalEmulsion, rms: number, index: number, coverage = 1, unexposed = false) {
  let variance = 0;
  for (let p = 0; p < 3; p++) {
    const q = imageProbability(e, p, index, unexposed);
    variance += e.weights[p] * AREA[p] * q * (1 - coverage * q);
  }
  const sigma = rms / 1000;
  return (e.dmax * e.dmax * variance) / (sigma * sigma * APERTURE_AREA);
}

/**
 * Density fluctuation of one layer: developed crystals minus the expected number, per pixel.
 * `position` maps a pixel to its index in the probability tables.
 */
export function crystalNoise(
  e: CrystalEmulsion, coating: number, position: (p: number) => number,
  width: number, height: number, pitch: number, seed: number,
  uniform: (x: number, y: number, seed: number) => number, normals: Float32Array,
  /** Count only one population (0 fast, 1 medium, 2 slow); omit for all three. */
  only?: number,
  /**
   * 1 = binomial counts (dye clouds in colour film); lower values move toward Poisson counts,
   * so grain keeps rising with density, as silver does. Variance is n * q * (1 - coverage * q).
   */
  coverage = 1,
  /** Count the crystals that did not develop (reversal silver). */
  unexposed = false,
): Float32Array {
  const noise = new Float32Array(width * height);
  const counts = AREA.map((area, p) => (coating * e.weights[p] * pitch * pitch) / area);
  for (let p = 0; p < 3; p++) {
    if (only !== undefined && p !== only) continue;
    const mean = counts[p], table = e.probabilities[p], whole = Math.floor(mean);
    const scale = (e.dmax * e.weights[p]) / mean;
    for (let y = 0, i = 0; y < height; y++) for (let x = 0; x < width; x++, i++) {
      const developed = e.fog + (1 - e.fog) * table[position(i)];
      const q = unexposed ? 1 - developed : developed;
      const fixed = coverage * mean, base = Math.floor(fixed);
      const n = coverage === 1 ? whole + (uniform(x, y, seed + p * 101 + 50) < mean - whole ? 1 : 0)
        : base + (uniform(x, y, seed + p * 101 + 50) < fixed - base ? 1 : 0);
      const u = uniform(x, y, seed + p * 101);
      let count = binomial(n, q, u, normals[(u * normals.length) | 0]) - n * q;
      if (coverage < 1) {
        const free = (1 - coverage) * mean * q, v = uniform(x, y, seed + p * 101 + 77);
        count += poisson(free, v, normals[(v * normals.length) | 0]) - free;
      }
      noise[i] += scale * count;
    }
  }
  return noise;
}
