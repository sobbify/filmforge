import { useEffect, useMemo, useRef, useState } from "react";
import { difference, HEAT, heatmap, lab, Metric, SIGNED, StagePreviews, stageSteps } from "@/lib/stageDiff";

type View = "before" | "after" | "heatmap";

export function StageInspector({ stages, title, onClose }: { stages: StagePreviews; title: string; onClose: () => void }) {
  const steps = useMemo(() => stageSteps(stages), [stages]);
  const [index, setIndex] = useState(0);
  const [view, setView] = useState<View>("heatmap");
  const [metric, setMetric] = useState<Metric>("colour");
  const [cumulative, setCumulative] = useState(false);
  const [sharedScale, setSharedScale] = useState(false);
  const [probe, setProbe] = useState<{ x: number; y: number } | null>(null);
  const canvas = useRef<HTMLCanvasElement>(null);

  const step = steps[Math.min(index, steps.length - 1)];
  const before = step && (cumulative ? steps[0].before : step.before);
  // Every step's difference, so the list can show how big each one is.
  const diffs = useMemo(() => steps.map(s => difference(cumulative ? steps[0].before : s.before, s.after, metric)), [steps, cumulative, metric]);
  const diff = diffs[Math.min(index, steps.length - 1)];
  const max = diff ? Math.max(2, sharedScale ? Math.max(...diffs.map(d => d.high)) : diff.high) : 1;

  useEffect(() => {
    const element = canvas.current;
    if (!element || !step) return;
    const image = view === "before" ? before! : view === "after" ? step.after : heatmap(diff, step.after.width, step.after.height, metric, max);
    element.width = image.width;
    element.height = image.height;
    element.getContext("2d")!.putImageData(image, 0, 0);
  }, [step, before, diff, view, metric, max]);

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.key === "Escape") onClose(); };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  if (!step) return null;

  const readout = () => {
    if (!probe) return "Tap or hover the image to measure a point.";
    const i = (probe.y * step.after.width + probe.x) * 4;
    const a = lab(before!.data, i), b = lab(step.after.data, i);
    const rgb = (d: Uint8ClampedArray) => `${d[i]}, ${d[i + 1]}, ${d[i + 2]}`;
    const dL = b[0] - a[0];
    return `RGB ${rgb(before!.data)} → ${rgb(step.after.data)} · ΔE ${Math.hypot(dL, b[1] - a[1], b[2] - a[2]).toFixed(1)} · lightness ${dL >= 0 ? "+" : ""}${dL.toFixed(1)}`;
  };

  const measure = (event: React.PointerEvent<HTMLCanvasElement>) => {
    const box = event.currentTarget.getBoundingClientRect();
    setProbe({
      x: Math.max(0, Math.min(step.after.width - 1, Math.floor((event.clientX - box.left) / box.width * step.after.width))),
      y: Math.max(0, Math.min(step.after.height - 1, Math.floor((event.clientY - box.top) / box.height * step.after.height))),
    });
  };

  const toggle = (on: boolean, label: string, action: () => void) => <button className={on ? "active" : ""} aria-pressed={on} onClick={action}>{label}</button>;
  const gradient = (metric === "colour" ? HEAT : SIGNED).map(c => `rgb(${c.join(",")})`).join(",");

  return <div className="modal-backdrop">
    <div className="microscope-modal inspector" role="dialog" aria-label="Stage inspector">
      <button className="close-modal" onClick={onClose} aria-label="Close">×</button>
      <div className="section-kicker">STAGE INSPECTOR / {title}</div>
      <h2>What each stage changed.</h2>
      <div className="inspector-steps">
        {steps.map((s, i) => <button key={s.id} className={s === step ? "active" : ""} onClick={() => setIndex(i)}>
          <b>{i + 1}. {s.label}</b><span>mean {diffs[i].mean.toFixed(1)}</span>
        </button>)}
      </div>
      <p className="muted">{step.about}</p>
      <canvas ref={canvas} className="inspector-canvas" onPointerMove={measure} onPointerDown={measure} />
      <p className="inspector-readout">{readout()}</p>
      {view === "heatmap" && <div className="inspector-legend">
        <span>{metric === "colour" ? "0" : `−${max.toFixed(0)} darker`}</span>
        <i style={{ background: `linear-gradient(90deg, ${gradient})` }} />
        <span>{metric === "colour" ? `${max.toFixed(0)}+ ΔE` : `brighter +${max.toFixed(0)}`}</span>
      </div>}
      <div className="inspector-tabs">
        {toggle(view === "before", cumulative ? "Source" : "Before", () => setView("before"))}
        {toggle(view === "after", "After", () => setView("after"))}
        {toggle(view === "heatmap", "Heatmap", () => setView("heatmap"))}
      </div>
      <div className="inspector-tabs">
        {toggle(metric === "colour", "Total difference", () => setMetric("colour"))}
        {toggle(metric === "lightness", "Brighter / darker", () => setMetric("lightness"))}
      </div>
      <div className="inspector-tabs">
        {toggle(cumulative, "Compare with source", () => setCumulative(!cumulative))}
        {toggle(sharedScale, "Same scale for all stages", () => setSharedScale(!sharedScale))}
      </div>
      <div className="microscope-meta">
        <span>MEAN <b>{diff.mean.toFixed(2)}</b></span>
        <span>99TH PERCENTILE <b>{diff.high.toFixed(1)}</b></span>
        <span>VISIBLY CHANGED <b>{Math.round(diff.visible * 100)}%</b></span>
      </div>
      <p className="muted">Measured in CIELAB on a preview of up to 720 px, sampled from the developed frame. About 2.3 is a just-noticeable difference.</p>
    </div>
  </div>;
}
