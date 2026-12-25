/**
 * Burn-in heatmap over the preview: during development each new stage preview
 * appears, then the areas that stage changed light up and fade. Each heatmap
 * shows that one change only. The finished picture is always shown clean.
 */
import { difference, heatmap } from "./stageDiff";

const LONG_SIDE = 720; // same grid as the engine's stage previews
const DELAY_MS = 250; // the new preview is seen on its own first
const HOLD_MS = 500;
const FADE_MS = 400;
/** How long each stage preview stays up, so its heatmap can play out. */
export const STAGE_MS = DELAY_MS + HOLD_MS + FADE_MS + 50;
const NOTICEABLE = 2.3; // CIELAB just-noticeable difference
const MIN_FULL_SCALE = 8; // keeps a faint change from glowing as hot as a big one

/** Point-samples like the engine's previews, so a preview and its full frame compare equal. */
function sample(image: ImageData, width: number, height: number) {
  if (image.width === width && image.height === height) return image;
  const out = new ImageData(width, height);
  for (let y = 0; y < height; y++) {
    const sy = Math.min(image.height - 1, Math.floor((y + 0.5) * image.height / height));
    for (let x = 0; x < width; x++) {
      const sx = Math.min(image.width - 1, Math.floor((x + 0.5) * image.width / width));
      const from = (sy * image.width + sx) * 4;
      out.data.set(image.data.subarray(from, from + 4), (y * width + x) * 4);
    }
  }
  return out;
}

export function createBurnIn(overlay: HTMLCanvasElement) {
  let previous: ImageData | null = null;
  let fade: Animation | null = null;

  return function show(frame: ImageData, burn: boolean) {
    const before = previous;
    previous = frame;
    if (!burn) { fade?.cancel(); return; } // cancelling leaves the overlay invisible
    if (!before || before === frame) return;

    const scale = Math.min(1, LONG_SIDE / Math.max(frame.width, frame.height));
    const width = Math.max(1, Math.round(frame.width * scale));
    const height = Math.max(1, Math.round(frame.height * scale));
    const diff = difference(sample(before, width, height), sample(frame, width, height), "colour");
    if (!diff.visible) return; // same picture, so the last heatmap still describes it

    const full = Math.max(MIN_FULL_SCALE, diff.high);
    const heat = diff.values.map(value => (value > NOTICEABLE ? Math.min(1, value / full) : 0));

    const image = heatmap({ ...diff, values: heat }, width, height, "colour", 1);
    for (let p = 0; p < heat.length; p++) image.data[p * 4 + 3] = Math.min(1, heat[p] * 1.8) * 190;
    overlay.width = width;
    overlay.height = height;
    overlay.getContext("2d")!.putImageData(image, 0, 0);

    fade?.cancel();
    const total = DELAY_MS + HOLD_MS + FADE_MS;
    fade = overlay.animate(
      [
        { opacity: 0 },
        { opacity: 0, offset: DELAY_MS / total },
        { opacity: 1, offset: (DELAY_MS + 100) / total },
        { opacity: 1, offset: (DELAY_MS + HOLD_MS) / total },
        { opacity: 0 },
      ],
      { duration: total, fill: "forwards" },
    );
  };
}

/** Keeps the overlay exactly on top of the preview canvas, including when zoomed. */
export function followCanvas(overlay: HTMLCanvasElement, base: HTMLCanvasElement) {
  const place = () => Object.assign(overlay.style, {
    left: `${base.offsetLeft}px`, top: `${base.offsetTop}px`,
    width: `${base.offsetWidth}px`, height: `${base.offsetHeight}px`,
  });
  const observer = new ResizeObserver(place);
  observer.observe(base);
  if (base.parentElement) observer.observe(base.parentElement);
  place();
  return () => observer.disconnect();
}
