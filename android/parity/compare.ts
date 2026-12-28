/**
 * Renders the same pictures through the web engine and the Android C++ engine and
 * fails if they differ by more than rounding. From the repository root:
 *   npx tsx android/parity/compare.ts
 */
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

class Pixels {
  data: Uint8ClampedArray; width: number; height: number;
  constructor(a: Uint8ClampedArray | number, b: number, c?: number) {
    if (typeof a === "number") { this.width = a; this.height = b; this.data = new Uint8ClampedArray(a * b * 4); }
    else { this.data = a; this.width = b; this.height = c!; }
  }
}
(globalThis as any).ImageData = Pixels;

const { developFrame, FILM_STOCKS, DEFAULT_CONTROLS, resolveControls } = await import("../../client/src/lib/filmEngine");
const { filmCurves, autoWhiteBalance, adjust } = await import("../../client/src/lib/exportAdjust");

const root = fileURLToPath(new URL("..", import.meta.url));
const cpp = join(root, "app/src/main/cpp");
const work = mkdtempSync(join(tmpdir(), "parity-"));
const binary = join(work, "engine");
execFileSync("g++", ["-std=c++17", "-O2", "-pthread", `-I${cpp}`,
  join(root, "parity/main.cpp"), join(cpp, "engine.cpp"), join(cpp, "adjust.cpp"), "-o", binary], { stdio: "inherit" });

/** A small scene with a gradient, coloured blocks, texture and clipped lamps. */
function scene(width: number, height: number, brightness: number) {
  const image = new ImageData(width, height);
  for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
    const u = x / width, v = y / height, i = (y * width + x) * 4;
    const lamp = (u - 0.7) ** 2 + (v - 0.3) ** 2 < 0.004 ? 255 : 0;
    const block = u < 0.3 && v > 0.6 ? [180, 40, 30] : u > 0.6 && v > 0.65 ? [30, 90, 160] : null;
    const base = block ?? [40 + 190 * u, 60 + 150 * v, 200 - 120 * u];
    const texture = ((x * 7 + y * 13) % 17) - 8;
    for (let c = 0; c < 3; c++) image.data[i + c] = lamp || base[c] * brightness + texture;
    image.data[i + 3] = 255;
  }
  return image;
}

let failures = 0;
function check(stockId: string, name: string, source: ImageData, auto: boolean, exposure: number, development: number, balance: boolean) {
  const stock = FILM_STOCKS.find(s => s.id === stockId)!;
  const controls = { ...DEFAULT_CONTROLS, autoExposure: auto, exposure, development };
  let expected = developFrame(source, stock, controls);
  if (balance) {
    const wb = autoWhiteBalance(expected, filmCurves(stock, resolveControls(source, controls)));
    expected = adjust(expected, { exposure: 0, temperature: 0, tint: 0, auto: wb });
  }
  const input = join(work, "in.rgba"), output = join(work, "out.rgba");
  writeFileSync(input, source.data);
  execFileSync(binary, [stockId, `${source.width}`, `${source.height}`, input, output,
    auto ? "1" : "0", `${exposure}`, `${development}`, balance ? "1" : "0"]);
  const actual = readFileSync(output);
  let worst = 0, differing = 0;
  for (let i = 0; i < actual.length; i++) {
    const d = Math.abs(actual[i] - expected.data[i]);
    if (d > worst) worst = d;
    if (d > 0) differing++;
  }
  const ok = worst <= 1;
  if (!ok) failures++;
  console.log(`${ok ? "ok  " : "FAIL"} ${stockId.padEnd(10)} ${name.padEnd(12)} worst ${worst}, ${(100 * differing / actual.length).toFixed(3)}% of values differ`);
}

const day = scene(300, 200, 1), night = scene(200, 300, 0.25);
for (const stock of FILM_STOCKS) check(stock.id, "day", day, true, 0, 0, false);
for (const id of ["liminal", "portra", "provia", "noir", "s8-trix"]) {
  check(id, "pushed", day, false, 0.5, 1, false);
  check(id, "pulled", night, true, -0.3, -1, false);
}
for (const id of ["liminal", "warmth", "portra", "e100"]) check(id, "auto WB", day, true, 0, 0, true);
// Large enough for the dye clouds and clumps to span whole pixels.
for (const id of ["liminal", "s8-500t"]) check(id, "fine grain", scene(1400, 1000, 1), true, 0, 0, false);

if (failures) { console.error(`${failures} comparison(s) failed`); process.exit(1); }
console.log("The two engines agree.");
