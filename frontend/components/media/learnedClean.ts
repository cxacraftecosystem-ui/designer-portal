import type { CleanPhotoOptions, CleanPhotoReport } from "@/lib/trace/cleanPhotoClient";
import type { DenoiseProbe } from "@/lib/trace/models/nafnet";
import type { FromWorker, ToWorker } from "@/lib/trace/worker/protocol";

export type LearnedCleanProgress = { readonly done: number; readonly total: number };

export type LearnedCleanReport = CleanPhotoReport & {
  readonly learnedDenoise?: unknown;
  readonly learnedDenoiseSkipped?: "BUDGET" | "UNAVAILABLE" | null;
};

export type LearnedCleanedPhoto = {
  readonly blob: Blob;
  readonly report: LearnedCleanReport;
  readonly width: number;
  readonly height: number;
};

type WorkerLike = {
  postMessage(message: ToWorker, options?: { transfer: Transferable[] }): void;
  terminate(): void;
  onmessage: ((event: MessageEvent) => void) | null;
  onerror: ((event: ErrorEvent) => void) | null;
};

export type LearnedCleanClient = { readonly spawn?: () => WorkerLike };

let nextRequestId = 1_000_000;

async function spawnWorker(client: LearnedCleanClient): Promise<WorkerLike> {
  if (client.spawn) return client.spawn();
  const { spawnTraceWorker } = await import("@/lib/trace/spawnTraceWorker");
  return spawnTraceWorker() as unknown as WorkerLike;
}

function cancelled(): Error {
  const error = new Error("The photo clean was cancelled.");
  error.name = "AbortError";
  return error;
}

function ask<T>(
  message: ToWorker,
  pick: (reply: FromWorker) => T | undefined,
  signal: AbortSignal | undefined,
  client: LearnedCleanClient,
  onReply?: (reply: FromWorker) => void
): Promise<T> {
  if (signal?.aborted) return Promise.reject(cancelled());
  return spawnWorker(client).then(
    (worker) =>
      new Promise<T>((resolve, reject) => {
        let settled = false;
        const finish = (action: () => void) => {
          if (settled) return;
          settled = true;
          signal?.removeEventListener("abort", onAbort);
          worker.terminate();
          action();
        };
        const onAbort = () => finish(() => reject(cancelled()));
        signal?.addEventListener("abort", onAbort);
        worker.onmessage = (event: MessageEvent) => {
          const reply = event.data as FromWorker;
          if (reply === null || typeof reply !== "object" || reply.requestId !== message.requestId) return;
          if (reply.type === "error") {
            finish(() => reject(new Error(reply.message)));
            return;
          }
          onReply?.(reply);
          const picked = pick(reply);
          if (picked !== undefined) finish(() => resolve(picked));
        };
        worker.onerror = () => finish(() => reject(new Error("The photo cleaner stopped before it finished.")));
        worker.postMessage(message);
      })
  );
}

export function probeLearnedDenoise(
  width: number,
  height: number,
  signal?: AbortSignal,
  client: LearnedCleanClient = {}
): Promise<DenoiseProbe | null> {
  return ask<DenoiseProbe | null>(
    { type: "probe-denoise", requestId: nextRequestId++, width, height },
    (reply) => (reply.type === "denoise-probe" ? reply.probe : undefined),
    signal,
    client
  );
}

export async function cleanPhotoLearned(
  file: Blob,
  options: CleanPhotoOptions = {},
  signal?: AbortSignal,
  onProgress?: (progress: LearnedCleanProgress) => void,
  client: LearnedCleanClient = {}
): Promise<LearnedCleanedPhoto> {
  const reply = await ask<Extract<FromWorker, { type: "cleaned" }>>(
    { type: "clean", requestId: nextRequestId++, file, image: null, options, encode: true, learned: true },
    (answer) => (answer.type === "cleaned" ? answer : undefined),
    signal,
    client,
    (answer) => {
      if (answer.type === "clean-progress") onProgress?.({ done: answer.done, total: answer.total });
    }
  );
  if (reply.blob === null) throw new Error("The cleaned photo came back empty.");
  return { blob: reply.blob, report: reply.report, width: reply.report.width, height: reply.report.height };
}
