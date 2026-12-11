import type { CleanPhotoOptions, CleanPhotoReport } from "./engine/cleanPhoto";
import { decodeRefusal, unreadableSizeSentence } from "./engine/decodeLimits";
import { memoryRefusal, webBudgetBytes } from "./engine/resources";
import { NOISE } from "./engine/spec.generated";
import { readImageSize } from "./imageDecode";
import {
  TraceCancelledError,
  TraceRefusedError,
  TraceUnavailableError,
  deviceMemoryGiB,
  type TraceWorkerLike,
} from "./traceClient";
import type { FromWorker, ToWorker, TransferableImage } from "./worker/protocol";

export type { CleanPhotoOptions, CleanPhotoParams, CleanPhotoReport } from "./engine/cleanPhoto";
export { CLEAN_PHOTO_CAPABILITIES, type CleanPhotoCapabilities } from "./engine/cleanPhotoCapabilities";
export type { TransferableImage } from "./worker/protocol";
export { TraceCancelledError, TraceRefusedError, TraceUnavailableError } from "./traceClient";

export interface CleanedPhoto {
  readonly blob: Blob;
  readonly report: CleanPhotoReport;
  readonly width: number;
  readonly height: number;
}

export interface CleanedPixels {
  readonly image: TransferableImage;
  readonly report: CleanPhotoReport;
}

export interface CleanPhotoClientOptions {
  readonly spawn?: () => TraceWorkerLike;
  readonly memoryGiB?: number;
}

type Cleaned = Extract<FromWorker, { type: "cleaned" }>;

let nextRequestId = 1;

export function cleanPhotoRefusal(width: number, height: number, memoryGiB: number | undefined = deviceMemoryGiB()): string | null {
  const tooLarge = decodeRefusal(width, height);
  if (tooLarge !== null) return tooLarge;
  return memoryRefusal(width * height * NOISE.cleanBytesPerPixel, webBudgetBytes(memoryGiB));
}

async function defaultSpawn(): Promise<() => TraceWorkerLike> {
  try {
    return (await import("./spawnTraceWorker")).spawnTraceWorker;
  } catch (err) {
    throw new TraceUnavailableError("The photo cleaner could not start in this browser.", { cause: err });
  }
}

async function request(
  message: Extract<ToWorker, { type: "clean" }>,
  transfer: Transferable[],
  signal: AbortSignal | undefined,
  options: CleanPhotoClientOptions,
): Promise<Cleaned> {
  if (signal?.aborted) throw new TraceCancelledError("The photo clean was cancelled.");
  const spawn = options.spawn ?? (await defaultSpawn());
  let worker: TraceWorkerLike;
  try {
    worker = spawn();
  } catch (err) {
    throw new TraceUnavailableError("The photo cleaner could not start in this browser.", { cause: err });
  }
  return new Promise<Cleaned>((resolve, reject) => {
    let settled = false;
    const finish = (action: () => void): void => {
      if (settled) return;
      settled = true;
      signal?.removeEventListener("abort", onAbort);
      worker.terminate();
      action();
    };
    const onAbort = (): void => finish(() => reject(new TraceCancelledError("The photo clean was cancelled.")));
    signal?.addEventListener("abort", onAbort);
    worker.onmessage = (event: MessageEvent) => {
      const reply = event.data as FromWorker;
      if (reply === null || typeof reply !== "object" || reply.requestId !== message.requestId) return;
      if (reply.type === "cleaned") finish(() => resolve(reply));
      else if (reply.type === "error") finish(() => reject(new TraceUnavailableError(reply.message)));
    };
    worker.onerror = () => finish(() => reject(new TraceUnavailableError("The photo cleaner stopped before it finished.")));
    worker.onmessageerror = () => finish(() => reject(new TraceUnavailableError("The cleaned photo could not be read back.")));
    worker.postMessage(message, { transfer });
  });
}

export async function cleanPhotoFile(
  file: Blob,
  options: CleanPhotoOptions = {},
  signal?: AbortSignal,
  client: CleanPhotoClientOptions = {},
): Promise<CleanedPhoto> {
  const size = await readImageSize(file);
  if (size === null) throw new TraceRefusedError(unreadableSizeSentence());
  const refusal = cleanPhotoRefusal(size.width, size.height, client.memoryGiB ?? deviceMemoryGiB());
  if (refusal !== null) throw new TraceRefusedError(refusal);
  const reply = await request(
    { type: "clean", requestId: nextRequestId++, file, image: null, options, encode: true },
    [],
    signal,
    client,
  );
  if (reply.blob === null) throw new TraceUnavailableError("The cleaned photo came back empty.");
  return { blob: reply.blob, report: reply.report, width: reply.report.width, height: reply.report.height };
}

export async function cleanPhotoPixels(
  image: TransferableImage,
  options: CleanPhotoOptions = {},
  signal?: AbortSignal,
  client: CleanPhotoClientOptions = {},
): Promise<CleanedPixels> {
  const refusal = cleanPhotoRefusal(image.width, image.height, client.memoryGiB ?? deviceMemoryGiB());
  if (refusal !== null) throw new TraceRefusedError(refusal);
  const reply = await request(
    { type: "clean", requestId: nextRequestId++, file: null, image, options, encode: false },
    [image.data],
    signal,
    client,
  );
  if (reply.image === null) throw new TraceUnavailableError("The cleaned photo came back empty.");
  return { image: reply.image, report: reply.report };
}
