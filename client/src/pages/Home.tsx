import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { faFilm } from "@fortawesome/free-solid-svg-icons";
import { FontAwesomeIcon } from "@fortawesome/react-fontawesome";
import { Camera, Download, FlaskConical, ImagePlus, Moon, RotateCcw, ScanLine, SlidersHorizontal, Sparkles, Sun, Upload, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { useTheme } from "@/contexts/ThemeContext";
import { autoExposure, resolveControls, DEFAULT_CONTROLS, DEFAULT_DEVELOPER_CONTROLS, DeveloperControls, FILM_STOCKS, FilmStockId, makePlaceholder, makeToneCurve, SimulationControls, ToneCurve } from "@/lib/filmEngine";
import { createBurnIn, followCanvas, STAGE_MS } from "@/lib/burnIn";
import { ExportDialog, type Development } from "@/components/ExportDialog";
import { StageInspector } from "@/components/StageInspector";
import type { StagePreviews } from "@/lib/stageDiff";
import { MicroscopeStats, MicroscopeView, renderMicroscope } from "@/lib/filmMicroscope";
import type { DevelopRequest, DevelopResponse } from "@/lib/film.worker";
import type { WorkerPool } from "flashraw/worker";

type Frame = { id: number; name: string; image: ImageData; thumbnail: string; stages: StagePreviews; state: "developed" | "developing" | "queued"; progress: number };
type CurveChannel = keyof DeveloperControls["curves"];
type CurveKey = keyof ToneCurve;

const initialControls: SimulationControls = { ...DEFAULT_CONTROLS, autoExposure: true };
const MAX_LONG_SIDE = 6000;
const MAX_PIXELS = 16_700_000; // largest canvas iOS Safari will draw
const PROCESSING_SCALES = [1, 0.75, 0.5, 0.25] as const;
const SHUTTERS = [1 / 60, 1, 2, 4, 8, 15, 30, 60];
const curveChannels: { id: CurveChannel; label: string }[] = [
  { id: "luma", label: "LUMA" }, { id: "red", label: "RED" }, { id: "green", label: "GREEN" }, { id: "blue", label: "BLUE" },
];
const curveKeys: { id: CurveKey; label: string }[] = [
  { id: "black", label: "BLACK" }, { id: "shadows", label: "SHADOWS" }, { id: "midtone", label: "MID" }, { id: "highlights", label: "HIGHLIGHTS" }, { id: "white", label: "WHITE" },
];

function formatTime(seconds: number) { return `${Math.floor(seconds / 60).toString().padStart(2, "0")}:${Math.floor(seconds % 60).toString().padStart(2, "0")}`; }
function scaledSize(image: ImageData, scale: number) { return { width: Math.max(1, Math.round(image.width * scale)), height: Math.max(1, Math.round(image.height * scale)) }; }
async function resizeForProcessing(image: ImageData, scale: number) {
  if (scale >= 1) return image;
  const { width, height } = scaledSize(image, scale);
  try {
    const bitmap = await createImageBitmap(image, { resizeWidth: width, resizeHeight: height, resizeQuality: "high" });
    const canvas = document.createElement("canvas");
    canvas.width = width; canvas.height = height;
    const context = canvas.getContext("2d", { willReadFrequently: true });
    if (!context) { bitmap.close(); throw new Error("Could not create a processing canvas"); }
    context.drawImage(bitmap, 0, 0);
    bitmap.close();
    const resized = context.getImageData(0, 0, width, height);
    canvas.width = 0; canvas.height = 0;
    return resized;
  } catch {
    // Older browsers may not support ImageBitmap resizing; use a smoothed canvas fallback.
    const input = document.createElement("canvas");
    input.width = image.width; input.height = image.height;
    const inputContext = input.getContext("2d");
    if (!inputContext) throw new Error("Could not create a processing canvas");
    inputContext.putImageData(image, 0, 0);
    const output = document.createElement("canvas");
    output.width = width; output.height = height;
    const outputContext = output.getContext("2d", { willReadFrequently: true });
    if (!outputContext) throw new Error("Could not create a resized image");
    outputContext.imageSmoothingEnabled = true;
    outputContext.imageSmoothingQuality = "high";
    outputContext.drawImage(input, 0, 0, width, height);
    const resized = outputContext.getImageData(0, 0, width, height);
    input.width = 0; input.height = 0; output.width = 0; output.height = 0;
    return resized;
  }
}
/** Small JPEG for the frame list, made once per developed frame. */
function makeThumbnail(image: ImageData) {
  const full = document.createElement("canvas"); full.width = image.width; full.height = image.height;
  full.getContext("2d")!.putImageData(image, 0, 0);
  const scale = Math.min(1, 320 / Math.max(image.width, image.height));
  const small = document.createElement("canvas"); small.width = Math.max(1, Math.round(image.width * scale)); small.height = Math.max(1, Math.round(image.height * scale));
  small.getContext("2d")!.drawImage(full, 0, 0, small.width, small.height);
  const url = small.toDataURL("image/jpeg", .9);
  full.width = 0; full.height = 0; small.width = 0; small.height = 0;
  return url;
}
function curvePoints(curve: ToneCurve) { const f = makeToneCurve(curve); return Array.from({ length: 41 }, (_, i) => `${i * 2.5},${100 - f(i / 40) * 100}`).join(" "); }

const RAW_EXTENSIONS = new Set(["3fr", "ari", "arw", "cr2", "cr3", "crw", "dcr", "dcs", "dng", "erf", "fff", "iiq", "kdc", "mef", "mos", "mrw", "nef", "nrw", "orf", "ori", "pef", "raf", "rw2", "rwl", "sr2", "srf", "srw", "x3f"]);
const RAW_ACCEPT = "image/*," + [...RAW_EXTENSIONS].map(extension => `.${extension}`).join(",");
let rawPoolPromise: Promise<WorkerPool> | null = null;

function getRawPool() {
  rawPoolPromise ??= import("flashraw/worker").then(({ createWorkerPool }) => createWorkerPool({ size: 1 }));
  return rawPoolPromise;
}

function fitImageData(image: ImageData) {
  const scale = Math.min(1, MAX_LONG_SIDE / Math.max(image.width, image.height), Math.sqrt(MAX_PIXELS / (image.width * image.height)));
  if (scale === 1) return image;
  const width = Math.max(1, Math.round(image.width * scale));
  const height = Math.max(1, Math.round(image.height * scale));
  const source = document.createElement("canvas");
  source.width = image.width; source.height = image.height;
  const sourceContext = source.getContext("2d");
  if (!sourceContext) throw new Error("Could not create an image canvas");
  sourceContext.putImageData(image, 0, 0);
  const output = document.createElement("canvas");
  output.width = width; output.height = height;
  const outputContext = output.getContext("2d", { willReadFrequently: true });
  if (!outputContext) throw new Error("Could not create a resized image");
  outputContext.imageSmoothingEnabled = true;
  outputContext.imageSmoothingQuality = "high";
  outputContext.drawImage(source, 0, 0, width, height);
  const resized = outputContext.getImageData(0, 0, width, height);
  source.width = 0; source.height = 0; output.width = 0; output.height = 0;
  return resized;
}

function decodeBrowserImage(file: File) {
  return new Promise<ImageData>((resolve, reject) => {
    const image = new Image();
    const url = URL.createObjectURL(file);
    const cleanup = () => URL.revokeObjectURL(url);
    image.onload = () => {
      try {
        const scale = Math.min(1, MAX_LONG_SIDE / Math.max(image.naturalWidth, image.naturalHeight), Math.sqrt(MAX_PIXELS / (image.naturalWidth * image.naturalHeight)));
        const canvas = document.createElement("canvas");
        canvas.width = Math.max(1, Math.round(image.naturalWidth * scale));
        canvas.height = Math.max(1, Math.round(image.naturalHeight * scale));
        const context = canvas.getContext("2d", { willReadFrequently: true });
        if (!context) throw new Error("Could not create an image canvas");
        context.drawImage(image, 0, 0, canvas.width, canvas.height);
        const pixels = context.getImageData(0, 0, canvas.width, canvas.height);
        canvas.width = 0; canvas.height = 0;
        resolve(pixels);
      } catch (error) { reject(error); }
      finally { cleanup(); }
    };
    image.onerror = () => { cleanup(); reject(new Error("The browser could not decode this image.")); };
    image.src = url;
  });
}

export default function Home() {
  const [stockId, setStockId] = useState<FilmStockId>("liminal");
  const stock = useMemo(() => FILM_STOCKS.find(s => s.id === stockId)!, [stockId]);
  const [controls, setControls] = useState(initialControls);
  const [developer, setDeveloper] = useState<DeveloperControls>(() => structuredClone(DEFAULT_DEVELOPER_CONTROLS));
  const [curveChannel, setCurveChannel] = useState<CurveChannel>("luma");
  const [processingScale, setProcessingScale] = useState<number>(1);
  const [source, setSource] = useState<ImageData>(() => makePlaceholder());
  const [result, setResult] = useState<ImageData>(() => makePlaceholder());
  const [frames, setFrames] = useState<Frame[]>([]);
  const [isExporting, setIsExporting] = useState(false);
  const [exporting, setExporting] = useState<ImageData | null>(null); // the frame shown in the export popup
  const closeExport = useCallback(() => setExporting(null), []);
  // How each frame was developed, so export follows the frame and not the current selection.
  const developedWith = useRef(new WeakMap<ImageData, Development>());
  const [progress, setProgress] = useState(1);
  const [progressStage, setProgressStage] = useState("Ready");
  const [progressFrame, setProgressFrame] = useState<ImageData | null>(null);
  const [isProcessing, setIsProcessing] = useState(false);
  const [elapsed, setElapsed] = useState(0);
  const [microscope, setMicroscope] = useState(false);
  const [inspecting, setInspecting] = useState(false);
  const [cameraOpen, setCameraOpen] = useState(false);
  const [isLoadingSource, setIsLoadingSource] = useState(false);
  const [importMessage, setImportMessage] = useState<{ kind: "status" | "error"; text: string } | null>(null);
  const { theme, toggleTheme } = useTheme();
  const meteredEv = useMemo(() => autoExposure(source), [source]);
  const processingSize = useMemo(() => scaledSize(source, processingScale), [source, processingScale]);
  const imageCanvas = useRef<HTMLCanvasElement>(null);
  const burnCanvas = useRef<HTMLCanvasElement>(null);
  const burnRef = useRef<ReturnType<typeof createBurnIn> | null>(null);
  const fileRef = useRef<HTMLInputElement>(null);
  const importAbortRef = useRef<AbortController | null>(null);
  const importTokenRef = useRef(0);
  const videoRef = useRef<HTMLVideoElement>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const grainCanvas = useRef<HTMLCanvasElement>(null);
  const workerRef = useRef<Worker | null>(null);
  const developmentTokenRef = useRef(0);
  const [scope, setScope] = useState<MicroscopeView>({ x: .5, y: .5, field: 120, layer: "all", mode: "clouds" });
  const [scopeStats, setScopeStats] = useState<MicroscopeStats | null>(null);

  useEffect(() => {
    if (!imageCanvas.current) return;
    const canvas = imageCanvas.current;
    const displayedFrame = isProcessing && progressFrame ? progressFrame : result;
    canvas.width = displayedFrame.width; canvas.height = displayedFrame.height;
    canvas.getContext("2d")!.putImageData(displayedFrame, 0, 0);
    if (burnCanvas.current) (burnRef.current ??= createBurnIn(burnCanvas.current))(displayedFrame, isProcessing && progressFrame !== null && progressStage !== "Source frame");
  }, [result, isProcessing, progressFrame]);
  useEffect(() => followCanvas(burnCanvas.current!, imageCanvas.current!), []);
  useEffect(() => {
    const canvas = grainCanvas.current;
    if (!microscope || !canvas) return;
    const stats: MicroscopeStats = { crystals: 0, developed: 0, subLatent: 0, photons: 0 };
    canvas.getContext("2d")!.putImageData(renderMicroscope(source, stock, controls, scope, canvas.width, canvas.height, stats), 0, 0);
    setScopeStats(stats);
  }, [microscope, source, stock, controls, scope]);
  useEffect(() => () => { importAbortRef.current?.abort(); streamRef.current?.getTracks().forEach(t => t.stop()); workerRef.current?.terminate(); }, []);
  // Loading or resetting abandons any development still running on the old image.
  const cancelDevelopment = () => { developmentTokenRef.current++; workerRef.current?.terminate(); workerRef.current = null; setIsProcessing(false); setProgress(1); setProgressStage("Ready"); setProgressFrame(null); };

  const loadFile = async (file: File) => {
    importAbortRef.current?.abort();
    const controller = new AbortController();
    importAbortRef.current = controller;
    const token = ++importTokenRef.current;
    const extension = file.name.split(".").pop()?.toLowerCase() ?? "";
    const isRaw = RAW_EXTENSIONS.has(extension);
    setIsLoadingSource(true);
    setImportMessage({ kind: "status", text: isRaw ? `Opening ${file.name} locally…` : `Loading ${file.name}…` });
    try {
      let next: ImageData;
      let rawSource: "sensor" | "preview" | null = null;
      let recovered = false;
      if (isRaw) {
        const pool = await getRawPool();
        const raw = await pool.open(file, { signal: controller.signal, limits: { maxSamples: 300_000_000, maxDimension: 40_000 } });
        try {
          setImportMessage({ kind: "status", text: `Decoding ${file.name} from camera RAW…` });
          const sourcePixels = raw.metadata.width * raw.metadata.height;
          const frame = await raw.decode({
            output: "rgba8",
            demosaic: sourcePixels > 50_000_000 ? "half-size" : "auto",
            previewFallback: true,
            limits: { maxSamples: 300_000_000, maxDimension: 40_000, maxOutputPixels: 60_000_000, maxMemory: 768 * 1024 * 1024 },
            signal: controller.signal,
          });
          rawSource = frame.source;
          recovered = frame.incomplete;
          next = fitImageData(new ImageData(frame.data, frame.width, frame.height));
        } finally { await raw.close().catch(() => undefined); }
      } else {
        next = await decodeBrowserImage(file);
      }
      if (controller.signal.aborted || token !== importTokenRef.current) return;
      cancelDevelopment(); setSource(next); setResult(next); setFrames([]);
      const message = isRaw
        ? rawSource === "preview"
          ? `${file.name} opened from its embedded camera preview; full sensor decode was unavailable.`
          : recovered
            ? `${file.name} decoded locally; damaged sensor data was recovered where possible.`
            : `${file.name} decoded locally from its RAW sensor data.`
        : `${file.name} loaded locally.`;
      setImportMessage({ kind: "status", text: message });
    } catch (error) {
      if (controller.signal.aborted || token !== importTokenRef.current) return;
      console.error("Could not import image", error);
      const reason = error instanceof Error ? error.message : "unsupported or damaged image file";
      setImportMessage({ kind: "error", text: `Could not open ${file.name}: ${reason}` });
    } finally {
      if (token === importTokenRef.current) {
        setIsLoadingSource(false);
        importAbortRef.current = null;
      }
    }
  };
  const startCamera = async () => {
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: "environment" } });
      streamRef.current = stream; setCameraOpen(true);
      requestAnimationFrame(() => { if (videoRef.current) videoRef.current.srcObject = stream; });
    } catch { alert("Camera access is unavailable. You can still import a local image."); }
  };
  const capture = () => {
    if (!videoRef.current) return;
    const c = document.createElement("canvas"); c.width = videoRef.current.videoWidth; c.height = videoRef.current.videoHeight;
    c.getContext("2d")!.drawImage(videoRef.current, 0, 0);
    const next = c.getContext("2d")!.getImageData(0, 0, c.width, c.height);
    cancelDevelopment(); setSource(next); setResult(next); setCameraOpen(false); streamRef.current?.getTracks().forEach(t => t.stop());
  };
  const process = async () => {
    if (isProcessing) return;
    const developmentToken = ++developmentTokenRef.current;
    setIsProcessing(true); setElapsed(0); setProgress(0);
    setProgressStage(processingScale < 1 ? "Preparing reduced frame" : "Source frame"); setProgressFrame(null);
    const started = performance.now();
    let worker: Worker | null = null;
    try {
      const processingSource = await resizeForProcessing(source, processingScale);
      if (developmentToken !== developmentTokenRef.current) return;
      if (processingScale < 1) {
        setProgressStage(`Processing ${processingSource.width} × ${processingSource.height}`);
      }
      worker = new Worker(new URL("../lib/film.worker.ts", import.meta.url), { type: "module" });
      workerRef.current = worker;
      const activeWorker = worker;
      const stages: StagePreviews = {};
      const finish = () => { activeWorker.terminate(); if (workerRef.current === activeWorker) workerRef.current = null; if (developmentToken === developmentTokenRef.current) setIsProcessing(false); };
      // The worker is faster than the eye, so its messages are played back one at a time.
      let playback = Promise.resolve();
      const play = (show: () => void, hold = 0) => {
        playback = playback.then(() => {
          if (developmentToken !== developmentTokenRef.current) return;
          show();
          return new Promise<void>(resolve => setTimeout(resolve, hold));
        });
      };
      activeWorker.onmessage = (event: MessageEvent<DevelopResponse>) => {
        if (developmentToken !== developmentTokenRef.current) return;
        const message = event.data;
        if (message.type === "progress") {
          stages[message.stage] = message.preview;
          if (message.stage === "Crystal density") return; // looks the same as Halation
          play(() => { setProgress(message.progress); setProgressStage(message.stage); setProgressFrame(message.preview); }, message.stage === "Source frame" ? 300 : STAGE_MS);
          return;
        }
        const developed = message.image;
        const seconds = (performance.now() - started) / 1000;
        play(() => {
        developedWith.current.set(developed, { stock: FILM_STOCKS.find(s => s.id === stockId)!, controls: resolveControls(processingSource, controls) });
        setElapsed(seconds); setResult(developed);
        setProgressStage("Scan complete"); setProgressFrame(null);
        setFrames(prev => [{ id: Date.now(), name: `${stock.name} / ${new Date().toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}`, image: developed, thumbnail: makeThumbnail(developed), stages, state: "developed" as const, progress: 1 }, ...prev].slice(0, 4));
        finish();
        });
      };
      activeWorker.onerror = () => { finish(); setProgress(1); setProgressStage("Development failed"); setProgressFrame(null); alert("Development failed. Try a smaller image."); };
      activeWorker.postMessage({ source: processingSource, stockId, controls, developer } satisfies DevelopRequest);
    } catch (error) {
      worker?.terminate();
      if (developmentToken !== developmentTokenRef.current) return;
      if (workerRef.current === worker) workerRef.current = null;
      console.error("Could not prepare the processing image", error);
      setIsProcessing(false); setProgress(1); setProgressStage("Could not prepare image"); setProgressFrame(null);
      alert("Could not resize this image for processing. Try a smaller scale or use full size.");
    }
  };
  const exportFrame = async (image: ImageData) => {
    if (isExporting) return;
    setIsExporting(true);
    try {
      const canvas = document.createElement("canvas");
      canvas.width = image.width;
      canvas.height = image.height;
      const context = canvas.getContext("2d");
      if (!context) throw new Error("Could not create export canvas");
      context.putImageData(image, 0, 0);
      const blob = await new Promise<Blob>((resolve, reject) => {
        canvas.toBlob(encoded => encoded ? resolve(encoded) : reject(new Error("PNG encoding returned no data")), "image/png");
      });
      canvas.width = 0;
      canvas.height = 0;
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `filmforge-${stock.id}-${image.width}x${image.height}.png`;
      a.style.display = "none";
      document.body.appendChild(a);
      window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
      try { a.click(); } finally { a.remove(); }
      closeExport();
    } catch (error) {
      console.error("PNG export failed", error);
      alert("PNG export failed. Try again or use a smaller image.");
    } finally {
      setIsExporting(false);
    }
  };
  const reset = () => { importTokenRef.current++; importAbortRef.current?.abort(); importAbortRef.current = null; setIsLoadingSource(false); setImportMessage(null); cancelDevelopment(); const next = makePlaceholder(); setSource(next); setResult(next); setFrames([]); setControls(initialControls); setDeveloper(structuredClone(DEFAULT_DEVELOPER_CONTROLS)); setProgress(1); };
  const curve = developer.curves[curveChannel];
  const setCurveValue = (key: CurveKey, value: number) => setDeveloper(prev => ({ ...prev, curves: { ...prev.curves, [curveChannel]: { ...prev.curves[curveChannel], [key]: value } } }));
  const updateDeveloper = (patch: Partial<DeveloperControls>) => setDeveloper(prev => ({ ...prev, ...patch }));

  const processLabel = stock.process === "reversal" ? "REVERSAL → POSITIVE" : stock.process === "bw" ? "B&W NEGATIVE → POSITIVE" : "NEGATIVE → POSITIVE";

  const inspected = frames.find(frame => frame.image === result);
  return <div className="app-shell">
    {exporting && <ExportDialog image={exporting} development={developedWith.current.get(exporting)} defaultAuto={developedWith.current.get(exporting)?.stock.autoWhiteBalance ?? false} busy={isExporting} onCancel={closeExport} onDownload={exportFrame} />}
    <header className="topbar"><div className="wordmark"><FontAwesomeIcon icon={faFilm} className="film-brand-icon" aria-hidden="true" />FILMFORGE</div><div className="top-meta"><span className="status-dot" />LOCAL DARKROOM <span className="slash">/</span> NO UPLOADS <span className="slash">/</span> {formatTime(elapsed || 0)} LAST SCAN</div><div className="top-actions"><Button variant="ghost" size="sm" onClick={reset}><RotateCcw size={15} /> Reset</Button><Button variant={developer.enabled ? "default" : "outline"} size="sm" onClick={() => updateDeveloper({ enabled: !developer.enabled })}><SlidersHorizontal size={15} /> Dev mode {developer.enabled ? "on" : "off"}</Button><Button variant="outline" size="sm" onClick={() => setExporting(result)} disabled={isExporting} aria-busy={isExporting}><Download size={15} /> {isExporting ? "Preparing PNG…" : "Export hi-res PNG"}</Button></div></header>
    <main className="workbench">
      <aside className="left-rail"><section className="panel process-panel"><div className="section-kicker">01 / SOURCE</div><h2>Load a negative</h2><p className="muted">Your image stays on this device.</p><div className="source-actions"><Button variant="secondary" onClick={() => fileRef.current?.click()} disabled={isLoadingSource}>{isLoadingSource ? <><Upload className="spin" size={16} /> Importing…</> : <><Upload size={16} /> Import image</>}</Button><Button variant="outline" onClick={startCamera} disabled={isLoadingSource}><Camera size={16} /> Camera</Button><input ref={fileRef} type="file" accept={RAW_ACCEPT} hidden onChange={event => { const file = event.currentTarget.files?.[0]; event.currentTarget.value = ""; if (file) void loadFile(file); }} /></div><div className={`source-note ${importMessage?.kind === "error" ? "source-error" : ""}`} role={importMessage?.kind === "error" ? "alert" : "status"} aria-live="polite"><ImagePlus size={14} /><span>{isLoadingSource ? "Decoding locally; large RAW files can take a moment…" : importMessage?.text ?? "JPG, PNG, WebP + camera RAW · decoded on this device"}</span></div></section><section className="panel stock-panel"><div className="section-kicker">02 / EMULSION</div><h2>Choose your stock</h2><p className="muted">Different crystals, different latitude.</p><div className="stock-list">{FILM_STOCKS.map(item => <button key={item.id} className={`stock-card ${stockId === item.id ? "selected" : ""}`} onClick={() => setStockId(item.id)}><span className="stock-name">{item.name}</span><span className="stock-description">{item.descriptor}</span><span className="stock-specs">ISO {item.speed} <i /> RMS {item.rms[1]}</span></button>)}</div></section></aside>
      <section className="stage"><div className="stage-head"><div><h1>{stock.name}</h1><p>{stock.descriptor} · <span className="amber">{isProcessing ? "DEVELOPING" : "READY TO EXPOSE"}</span></p></div><div className="stage-status"><span className="status-dot" /> {isProcessing ? `${Math.round(progress * 100)}%` : "FRAME 001"}</div></div><div className="image-frame" title="Tap to zoom to actual pixels" onClick={e => { const frame = e.currentTarget; if (!frame.classList.contains("zoom")) frame.style.setProperty("--fit-height", `${frame.offsetHeight}px`); frame.classList.toggle("zoom"); }}><canvas ref={imageCanvas} /><canvas ref={burnCanvas} className="burn-in" aria-hidden="true" /><div className="frame-corner tl" /><div className="frame-corner tr" /><div className="frame-corner bl" /><div className="frame-corner br" />{isProcessing && <div className="scan-sweep" style={{ left: `${progress * 100}%` }} />}</div><div className="stage-foot"><span>{processLabel} · {result.width} × {result.height}px</span><span>{isProcessing ? `${progressStage.toUpperCase()} · INTERNAL PREVIEW` : "SCAN COMPLETE"}</span></div><button className="stage-inspect" onClick={() => setInspecting(true)} disabled={!inspected || isProcessing}>{inspected ? "See what each stage changed" : "Develop a frame to inspect its stages"}</button><div className="process-resolution"><label htmlFor="process-scale">PROCESS SIZE</label><select id="process-scale" value={processingScale} onChange={event => setProcessingScale(Number(event.target.value))} disabled={isProcessing}>{PROCESSING_SCALES.map(scale => { const size = scaledSize(source, scale); const label = scale === 1 ? "100% · Full resolution" : `${scale * 100}% · Reduced load`; return <option key={scale} value={scale}>{label} ({size.width} × {size.height})</option>; })}</select><small>Selected output: {processingSize.width} × {processingSize.height} px. Source stays unchanged.</small></div><div className="process-row"><Button className="develop-button" onClick={process} disabled={isProcessing || isLoadingSource}>{isProcessing ? <><FlaskConical className="spin" size={17} /> Developing…</> : <><FlaskConical size={17} /> Develop frame</>}</Button><div className="progress-track"><span style={{ width: `${progress * 100}%` }} /></div><button className="pause-button" onClick={cancelDevelopment} disabled={!isProcessing} title="Cancel development" aria-label="Cancel development"><X size={17} /></button></div></section>
      <aside className="right-rail"><section className="panel controls-panel"><div className="section-kicker">03 / CHEMISTRY</div><h2>Exposure & develop</h2><p className="muted">Model the dose, not a preset.</p><div className="curve-header"><span>AUTO EV {controls.autoExposure ? `${meteredEv > 0 ? "+" : ""}${meteredEv.toFixed(1)}` : ""}</span><button className="dev-toggle" aria-pressed={!!controls.autoExposure} onClick={() => setControls({ ...controls, autoExposure: !controls.autoExposure })}>{controls.autoExposure ? "ON" : "OFF"}</button></div><Control label={controls.autoExposure ? "EV COMPENSATION" : "EXPOSURE / EV"} value={controls.exposure} min={-4} max={2} step={.1} display={`${controls.exposure > 0 ? "+" : ""}${controls.exposure.toFixed(1)}`} onChange={v => setControls({ ...controls, exposure: v })} /><Control label="DEVELOPMENT TIME" value={controls.development} min={-1} max={1} step={.1} display={`${controls.development > 0 ? "+" : ""}${controls.development.toFixed(1)}`} onChange={v => setControls({ ...controls, development: v })} /><Control label="WHITE BALANCE" value={controls.temperature} min={-1} max={1} step={.05} display={controls.temperature < 0 ? "COOL" : controls.temperature > 0 ? "WARM" : "NEUTRAL"} onChange={v => setControls({ ...controls, temperature: v })} /><div className="curve-header"><span>PER-PIXEL CRYSTALS</span><button className="dev-toggle" aria-pressed={controls.crystals ?? true} onClick={() => setControls({ ...controls, crystals: !(controls.crystals ?? true) })}>{(controls.crystals ?? true) ? "ON" : "OFF"}</button></div><Control label="GRAIN AMOUNT" value={controls.grain} min={0} max={3} step={.05} display={`${Math.round(controls.grain * 100)}%`} onChange={v => setControls({ ...controls, grain: v })} /><Control label="GRAIN CLUMPING" value={controls.clump ?? 1} min={0} max={2} step={.05} display={`${Math.round((controls.clump ?? 1) * 100)}%`} onChange={v => setControls({ ...controls, clump: v })} /><Control label="HALATION" value={controls.halation} min={0} max={2} step={.05} display={`${Math.round(controls.halation * 100)}%`} onChange={v => setControls({ ...controls, halation: v })} /><Control label="LENS FALLOFF" value={controls.lens ?? 1} min={0} max={1} step={.05} display={`${Math.round((controls.lens ?? 1) * 100)}%`} onChange={v => setControls({ ...controls, lens: v })} /><Control label="SHUTTER (RECIPROCITY)" value={Math.max(0, SHUTTERS.indexOf(controls.shutter ?? SHUTTERS[0]))} min={0} max={SHUTTERS.length - 1} step={1} display={(controls.shutter ?? 0) < 1 ? "1/60 s" : `${controls.shutter} s`} onChange={v => setControls({ ...controls, shutter: SHUTTERS[v] })} /></section>
        <section className={`panel dev-panel ${developer.enabled ? "active" : ""}`}><div className="dev-head"><div><div className="section-kicker">04 / DEVELOPER MODE</div><h2>Emulsion lab</h2></div><button className="dev-toggle" onClick={() => updateDeveloper({ enabled: !developer.enabled })}><SlidersHorizontal size={14} /> {developer.enabled ? "ON" : "OFF"}</button></div>{developer.enabled ? <><p className="muted">Neighbor-aware grain and custom scan curves. Changes apply on the next development.</p><Control label="SCATTER + COUPLER SPREAD" value={developer.neighborhood} min={0} max={1} step={.01} display={`${Math.round(developer.neighborhood * 100)}%`} onChange={v => updateDeveloper({ neighborhood: v })} /><Control label="CRYSTAL POPULATION" value={developer.grainPopulation} min={4} max={24} step={1} display={`${developer.grainPopulation}`} onChange={v => updateDeveloper({ grainPopulation: v })} /><Control label="GRAIN FIELD SCALE" value={developer.grainScale} min={.25} max={2.5} step={.05} display={`${developer.grainScale.toFixed(2)}×`} onChange={v => updateDeveloper({ grainScale: v })} /><div className="curve-header"><span>TONE CURVE</span><span>{curveChannel.toUpperCase()}</span></div><div className="curve-tabs">{curveChannels.map(channel => <button key={channel.id} className={curveChannel === channel.id ? "selected" : ""} onClick={() => setCurveChannel(channel.id)}>{channel.label}</button>)}</div><div className="curve-editor"><svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-label={`${curveChannel} tone curve`}><path d="M 0 100 L 100 0" className="curve-grid-line" /><polyline points={curvePoints(curve)} className="curve-line" /></svg><div className="curve-dots">{[curve.black, curve.shadows, curve.midtone, curve.highlights, curve.white].map((value, index) => <span key={index} style={{ left: `${index * 25}%`, bottom: `${value * 100}%` }} />)}</div></div>{curveKeys.map(item => <Control key={item.id} label={item.label} value={curve[item.id]} min={0} max={1} step={.01} display={curve[item.id].toFixed(2)} onChange={v => setCurveValue(item.id, v)} />)}</> : <div className="dev-off"><SlidersHorizontal size={20} /><span>Enable to adjust diffusion, crystal population, grain size and curves.</span></div>}</section>
        <section className="panel queue-panel"><div className="queue-head"><div><div className="section-kicker">05 / DEVELOPED</div><h2>Developed frames</h2></div><span className="count-badge">{frames.length.toString().padStart(2, "0")}</span></div>{frames.length === 0 ? <div className="empty-queue"><ScanLine size={24} /><span>No frames yet.</span><small>Develop a frame to pin it here.</small></div> : <div className="frame-list">{frames.slice(0, 4).map(frame => <button className="frame-thumb" key={frame.id} onClick={() => setResult(frame.image)}><img src={frame.thumbnail} alt="" /><span>{frame.name}</span></button>)}</div>}</section><button className="microscope-link" onClick={() => setMicroscope(true)}><Sparkles size={15} /> Open grain microscope <span>↗</span></button></aside>
    </main>
    <footer className="footer"><span>FILMFORGE / OPEN SOURCE DARKROOM</span><span>CRYSTAL STATISTICS · BASE HALATION · DIR COUPLERS · SCAN + PRINT</span><Button className="footer-theme-toggle" variant="outline" size="sm" onClick={toggleTheme} aria-label={theme === "light" ? "Enable dark mode" : "Enable light mode"} aria-pressed={theme === "dark"}>{theme === "light" ? <Moon size={14} /> : <Sun size={14} />} {theme === "light" ? "Dark mode" : "Light mode"}</Button></footer>
    {cameraOpen && <div className="modal-backdrop"><div className="camera-modal"><button className="close-modal" onClick={() => { setCameraOpen(false); streamRef.current?.getTracks().forEach(t => t.stop()); }}><X size={18} /></button><video ref={videoRef} autoPlay playsInline /><Button onClick={capture}><Camera size={16} /> Expose frame</Button></div></div>}
    {inspecting && inspected && <StageInspector stages={inspected.stages} title={inspected.name} onClose={() => setInspecting(false)} />}
    {microscope && <div className="modal-backdrop"><div className="microscope-modal"><button className="close-modal" onClick={() => setMicroscope(false)}><X size={18} /></button><div className="section-kicker">GRAIN MICROSCOPE / {stock.name}</div><h2>The image is a field of crystals.</h2><p className="muted">{scope.mode === "crystals" ? "After first development: silver where a crystal caught four or more photons (or fogged). Pale crystals stayed undeveloped; each dot is one absorbed photon." : "The finished film, once the unused silver halide is removed."} A sparse sample of the emulsion; halation and coupler diffusion are not shown.</p><div className="microscope-view"><canvas ref={grainCanvas} width={620} height={340} /></div><div className="curve-tabs">{(["clouds", "crystals"] as const).map(mode => <button key={mode} className={scope.mode === mode ? "selected" : ""} onClick={() => setScope({ ...scope, mode })}>{mode === "clouds" ? (stock.process === "bw" ? "FINISHED SILVER" : "DYE CLOUDS") : "CRYSTALS"}</button>)}</div>{stock.process !== "bw" && <div className="curve-tabs">{(["all", 0, 1, 2] as const).map(layer => <button key={layer} className={scope.layer === layer ? "selected" : ""} onClick={() => setScope({ ...scope, layer })}>{layer === "all" ? "ALL" : ["RED", "GREEN", "BLUE"][layer]}</button>)}</div>}<Control label="FRAME POSITION X" value={scope.x} min={0} max={1} step={.005} display={`${Math.round(scope.x * 100)}%`} onChange={x => setScope({ ...scope, x })} /><Control label="FRAME POSITION Y" value={scope.y} min={0} max={1} step={.005} display={`${Math.round(scope.y * 100)}%`} onChange={y => setScope({ ...scope, y })} /><Control label="FIELD WIDTH" value={scope.field} min={20} max={400} step={10} display={`${scope.field} µm`} onChange={field => setScope({ ...scope, field })} /><div className="microscope-meta"><span>STOCK <b>{stock.name}</b></span><span>RMS <b>{stock.rms[1]}</b></span>{scopeStats && scopeStats.crystals > 0 && <><span>DEVELOPED <b>{Math.round((100 * scopeStats.developed) / scopeStats.crystals)}%</b></span><span>SUB-LATENT <b>{Math.round((100 * scopeStats.subLatent) / scopeStats.crystals)}%</b></span><span>PHOTONS / CRYSTAL <b>{(scopeStats.photons / scopeStats.crystals).toFixed(1)}</b></span></>}</div></div></div>}
  </div>;
}

function Control({ label, value, min, max, step, display, onChange }: { label: string; value: number; min: number; max: number; step: number; display: string; onChange: (value: number) => void }) { return <label className="control"><span><b>{label}</b><em>{display}</em></span><input type="range" min={min} max={max} step={step} value={value} onChange={e => onChange(Number(e.target.value))} /></label>; }
