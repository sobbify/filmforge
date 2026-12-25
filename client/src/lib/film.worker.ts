import { developFrame, FILM_STOCKS, type DeveloperControls, type FilmStockId, type SimulationControls } from "./filmEngine";

export type DevelopRequest = { source: ImageData; stockId: FilmStockId; controls: SimulationControls; developer: DeveloperControls };
export type DevelopResponse = { type: "progress"; progress: number; stage: string; preview: ImageData } | { type: "done"; image: ImageData };

const post = (message: DevelopResponse, transfer: Transferable[] = []) =>
  (self as unknown as { postMessage(m: unknown, t: Transferable[]): void }).postMessage(message, transfer);

self.onmessage = (event: MessageEvent<DevelopRequest>) => {
  const { source, stockId, controls, developer } = event.data;
  const stock = FILM_STOCKS.find(item => item.id === stockId)!;
  const image = developFrame(source, stock, controls, developer, (progress, stage, preview) =>
    post({ type: "progress", progress, stage, preview }, [preview.data.buffer]));
  post({ type: "done", image }, [image.data.buffer]);
};
