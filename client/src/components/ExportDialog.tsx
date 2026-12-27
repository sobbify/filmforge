import { useEffect, useMemo, useRef, useState } from "react";
import { X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { adjust, autoWhiteBalance, filmCurves } from "@/lib/exportAdjust";
import type { SimulationControls } from "@/lib/filmEngine";
import type { FilmStock } from "@/lib/filmStocks";

const PREVIEW_SIDE = 640;
const AUTO_NOTES = {
  corrected: "Colour cast corrected.",
  neutral: "Already close to neutral.",
  monochrome: "Black-and-white frame: left as it is.",
  unsure: "Too little usable tone to judge: left as it is.",
};

function previewOf(image: ImageData) {
  const scale = Math.min(1, PREVIEW_SIDE / Math.max(image.width, image.height));
  if (scale === 1) return image;
  const full = document.createElement("canvas");
  full.width = image.width; full.height = image.height;
  full.getContext("2d")!.putImageData(image, 0, 0);
  const small = document.createElement("canvas");
  small.width = Math.max(1, Math.round(image.width * scale)); small.height = Math.max(1, Math.round(image.height * scale));
  const context = small.getContext("2d")!;
  context.imageSmoothingQuality = "high";
  context.drawImage(full, 0, 0, small.width, small.height);
  return context.getImageData(0, 0, small.width, small.height);
}

/** How a frame was developed; missing for a source that was never developed. */
export type Development = { stock: FilmStock; controls: SimulationControls };

type Props = { image: ImageData; development?: Development; busy: boolean; defaultAuto: boolean; onCancel: () => void; onDownload: (image: ImageData) => void };

export function ExportDialog({ image, development, busy, defaultAuto, onCancel, onDownload }: Props) {
  const [exposure, setExposure] = useState(0);
  const [temperature, setTemperature] = useState(0);
  const [tint, setTint] = useState(0);
  const [useAuto, setUseAuto] = useState(defaultAuto);
  const [rendering, setRendering] = useState(false);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const preview = useMemo(() => previewOf(image), [image]);
  const auto = useMemo(() => (useAuto
    ? autoWhiteBalance(image, development ? filmCurves(development.stock, development.controls) : null)
    : null), [image, development, useAuto]);
  const adjustments = { exposure, temperature, tint, auto };

  useEffect(() => {
    const canvas = canvasRef.current!;
    canvas.width = preview.width; canvas.height = preview.height;
    canvas.getContext("2d")!.putImageData(adjust(preview, adjustments), 0, 0);
  }, [preview, exposure, temperature, tint, auto]);
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.key === "Escape") onCancel(); };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onCancel]);

  const download = () => {
    setRendering(true);
    // Let the button repaint before the full-size pass blocks the page.
    setTimeout(() => {
      try { onDownload(adjust(image, adjustments)); }
      catch (error) { console.error("Export adjustments failed", error); alert("Export failed. Try a smaller image."); }
      setRendering(false);
    }, 30);
  };
  const slider = (label: string, value: number, shown: string, set: (v: number) => void, range: number, step: number) =>
    <label className="export-slider"><span>{label}</span><output>{shown}</output>
      <input type="range" min={-range} max={range} step={step} value={value} onChange={e => set(Number(e.target.value))} onDoubleClick={() => set(0)} /></label>;
  const signed = (v: number, digits = 0) => `${v > 0 ? "+" : ""}${v.toFixed(digits)}`;

  return <div className="modal-backdrop" onClick={e => { if (e.target === e.currentTarget) onCancel(); }}>
    <div className="export-modal" role="dialog" aria-modal="true" aria-label="Export options">
      <button className="close-modal" onClick={onCancel} aria-label="Close export options"><X size={16} /></button>
      <h2>Export PNG</h2>
      <canvas ref={canvasRef} />
      <label className="export-auto"><input type="checkbox" checked={useAuto} autoFocus onChange={e => setUseAuto(e.target.checked)} /> Auto white balance</label>
      <p className="export-note" aria-live="polite">{auto ? AUTO_NOTES[auto.status] : "Off: the film's own colour is kept."}</p>
      {slider("Exposure", exposure, `${signed(exposure, 1)} EV`, setExposure, 2, 0.1)}
      {slider("Temperature", temperature, signed(temperature), setTemperature, 100, 1)}
      {slider("Tint", tint, signed(tint), setTint, 100, 1)}
      <div className="export-actions">
        <Button variant="outline" size="sm" onClick={() => { setExposure(0); setTemperature(0); setTint(0); setUseAuto(defaultAuto); }}>Reset</Button>
        <Button size="sm" onClick={download} disabled={rendering || busy}>{rendering || busy ? "Preparing…" : "Download"}</Button>
      </div>
    </div>
  </div>;
}
