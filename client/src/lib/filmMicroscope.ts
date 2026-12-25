/**
 * Grain microscope: forms the latent image crystal by crystal for a small patch of the frame.
 *
 * Each crystal gets a population, a log-normal size (and with it a sensitivity, since a bigger
 * crystal presents a bigger target), and a Poisson number of absorbed photons for the light that
 * reaches its spot. Four or more make a developable latent image; a few crystals develop anyway
 * (fog). The expected developed fraction is exactly the probability table developFrame uses.
 *
 * It shows a sparse sample of a thin slice, not every crystal in the coating, and not the exact
 * noise pattern of the developed print. Halation and coupler diffusion are ignored.
 */
import {
  buildEmulsion, hash, layerGains, lensTransmission, PHOTONS_TO_DEVELOP, resolveControls,
  sceneExposure, srgbToLinear, type FilmStock, type SimulationControls, type Triple,
} from "./filmEngine";
import { poisson } from "./filmCrystals";

export type MicroscopeView = {
  /** Position in the frame, 0..1. */
  x: number;
  y: number;
  /** Width of the field of view in microns. */
  field: number;
  layer: "all" | 0 | 1 | 2;
  mode: "crystals" | "clouds";
};

/** Counts for the crystals whose centres lie inside the view. */
export type MicroscopeStats = {
  crystals: number;
  /** Developed, including fog. */
  developed: number;
  /** Caught 1-3 photons: a sub-image too small to develop. */
  subLatent: number;
  /** Photons absorbed by all crystals in view. */
  photons: number;
};

const CRYSTAL_RADIUS = [1.1, 0.8, 0.55]; // median radius of fast, medium, slow crystals, microns
const AREA = [1.6, 1, 0.65];
const DYES = [[205, 70, 25], [40, 190, 90], [10, 40, 200]]; // light absorbed by cyan, magenta, yellow dye
const SILVER = [190, 190, 190];
const CELL = 3; // microns
const PER_CELL = 4;

/** Standard normal from two uniform numbers, limited to the range the probability tables cover. */
function gaussian(u: number, v: number) {
  const z = Math.sqrt(-2 * Math.log(Math.max(u, 1e-12))) * Math.cos(2 * Math.PI * v);
  return z < -3 ? -3 : z > 3 ? 3 : z;
}

type Shape = "round" | "hexagon" | "square";

export function renderMicroscope(
  source: ImageData, stock: FilmStock, controls: SimulationControls, view: MicroscopeView,
  width: number, height: number, stats?: MicroscopeStats,
): ImageData {
  const out = new ImageData(width, height);
  const bw = stock.process === "bw";
  const positive = stock.process === "reversal" || !!stock.silverReversal;
  const model = buildEmulsion(stock, controls.development);
  const gains = layerGains(stock, resolveControls(source, controls));
  const micronsPerPixel = view.field / width;
  const frameMicrons = (stock.frame ?? 36000) / Math.max(source.width, source.height);
  const originX = view.x * source.width * frameMicrons - view.field / 2;
  const originY = view.y * source.height * frameMicrons - (height * micronsPerPixel) / 2;
  const absorbed = new Float32Array(width * height * 3);
  if (stats) stats.crystals = stats.developed = stats.subLatent = stats.photons = 0;

  const layers = bw ? [0] : view.layer === "all" ? [0, 1, 2] : [view.layer];
  const layered: Triple = [0, 0, 0];
  const exposureAt = (ux: number, uy: number, c: number) => {
    const px = Math.max(0, Math.min(source.width - 1, Math.floor(ux / frameMicrons)));
    const py = Math.max(0, Math.min(source.height - 1, Math.floor(uy / frameMicrons)));
    const i = (py * source.width + px) * 4;
    sceneExposure(stock, gains, srgbToLinear(source.data[i] / 255), srgbToLinear(source.data[i + 1] / 255), srgbToLinear(source.data[i + 2] / 255), layered);
    return layered[c] * lensTransmission(stock, controls, px, py, source.width, source.height);
  };

  // Crystal numbers follow density share divided by grain area: many small crystals, fewer large.
  const share = stock.curve.weights.map((w, p) => w / AREA[p]);
  const totalShare = share[0] + share[1] + share[2];
  const sizeScale = Math.sqrt(stock.cloud / 8);

  /** Anti-aliased filled shape; `edge` > 0 draws only an outline that many pixels wide. */
  const splat = (cx: number, cy: number, radius: number, colour: number[], strength: number,
    shape: Shape = "round", angle = 0, soft = false, edge = 0) => {
    const r = radius / micronsPerPixel, reach = r * 1.45 + 1;
    const cos = Math.cos(angle), sin = Math.sin(angle);
    for (let y = Math.max(0, Math.floor(cy - reach)); y <= Math.min(height - 1, Math.ceil(cy + reach)); y++) {
      for (let x = Math.max(0, Math.floor(cx - reach)); x <= Math.min(width - 1, Math.ceil(cx + reach)); x++) {
        const dx = x - cx, dy = y - cy;
        let d: number;
        if (shape === "round") d = Math.hypot(dx, dy);
        else {
          const u = Math.abs(dx * cos + dy * sin), v = Math.abs(dy * cos - dx * sin);
          d = shape === "square" ? Math.max(u, v) : Math.max(u, u * 0.5 + v * 0.8660254);
        }
        let cover: number;
        if (soft) cover = d < r ? (1 - (d / r) ** 2) ** 2 : 0;
        else {
          cover = Math.max(0, Math.min(1, r - d + 0.5));
          if (edge) cover -= Math.max(0, Math.min(1, r - edge - d + 0.5));
        }
        if (cover <= 0) continue;
        const k = strength * cover, at = (y * width + x) * 3;
        for (let ch = 0; ch < 3; ch++) absorbed[at + ch] += colour[ch] * k;
      }
    }
  };

  // Developed silver is a tangle of filaments, not a solid copy of the crystal.
  const stacking = layers.length > 1 ? 0.55 : 1; // keeps three superimposed layers readable
  const silver = (x: number, y: number, radius: number, random: (k: number) => number) => {
    splat(x, y, radius * 0.6, SILVER, 0.55 * stacking);
    for (let k = 0; k < 7; k++) {
      const a = random(20 + k) * 2 * Math.PI, far = radius * (0.35 + 0.75 * random(30 + k));
      splat(x + (Math.cos(a) * far) / micronsPerPixel, y + (Math.sin(a) * far) / micronsPerPixel, radius * 0.28, SILVER, 0.8 * stacking);
    }
  };

  const margin = 4 * CELL;
  for (const c of layers) {
    const seed = stock.speed + 1009 * (c + 1);
    for (let cellY = Math.floor((originY - margin) / CELL); cellY * CELL < originY + height * micronsPerPixel + margin; cellY++) {
      for (let cellX = Math.floor((originX - margin) / CELL); cellX * CELL < originX + view.field + margin; cellX++) {
        for (let n = 0; n < PER_CELL; n++) {
          const random = (k: number) => hash(cellX, cellY, seed + n * 17 + k);
          const ux = (cellX + random(0)) * CELL, uy = (cellY + random(1)) * CELL;
          const pick = random(2) * totalShare;
          const population = pick < share[0] ? 0 : pick < share[0] + share[1] ? 1 : 2;
          const z = gaussian(random(3), random(4));
          const logH = Math.log10(Math.max(exposureAt(ux, uy, c), 1e-7) / 0.18) + model.speedShift;
          const mean = PHOTONS_TO_DEVELOP * Math.pow(10, logH - stock.curve.centres[population] + z * stock.curve.spread);
          const u = random(5);
          const photons = poisson(mean, u, gaussian(random(6), random(7)));
          const developed = photons >= PHOTONS_TO_DEVELOP || random(8) < model.fog;

          const x = (ux - originX) / micronsPerPixel, y = (uy - originY) / micronsPerPixel;
          if (stats && x >= 0 && x < width && y >= 0 && y < height) {
            stats.crystals++;
            stats.photons += photons;
            if (developed) stats.developed++;
            else if (photons > 0) stats.subLatent++;
          }
          // Projected area grows with sensitivity, so radius grows with its square root.
          const radius = CRYSTAL_RADIUS[population] * sizeScale * Math.pow(10, (z * stock.curve.spread) / 2);
          const angle = random(9) * Math.PI;
          const shape: Shape = stock.habit === "tabular" ? "hexagon" : "square";
          if (view.mode === "crystals") {
            // The emulsion after first development: exposed crystals have turned to silver.
            if (developed) {
              silver(x, y, radius, random);
            } else {
              splat(x, y, radius, [30, 42, 70], 0.55, shape, angle);
              splat(x, y, radius, [110, 100, 80], 0.6, shape, angle, false, 1);
              // Sub-latent specks: one dot per absorbed photon.
              for (let k = 0; k < Math.min(photons, PHOTONS_TO_DEVELOP - 1); k++) {
                const a = angle + (k * 2 * Math.PI) / 3;
                splat(x + (Math.cos(a) * radius * 0.45) / micronsPerPixel, y + (Math.sin(a) * radius * 0.45) / micronsPerPixel,
                  radius * 0.14, [220, 200, 140], 0.9);
              }
            }
          } else if (developed !== positive) {
            // Final image, after the unused halide is removed. Reversal films form it from the
            // crystals that were not exposed. Colour leaves dye clouds, black & white leaves silver.
            if (bw) silver(x, y, radius, random);
            else splat(x, y, radius * 2, DYES[c], 0.6 * stacking, "round", 0, true);
          }
        }
      }
    }
  }

  const base = [232, 226, 212];
  for (let p = 0; p < width * height; p++) {
    // Absorption stacks multiplicatively, like light passing through successive layers.
    for (let ch = 0; ch < 3; ch++) out.data[p * 4 + ch] = base[ch] * Math.exp(-absorbed[p * 3 + ch] / 200);
    out.data[p * 4 + 3] = 255;
  }
  return out;
}
