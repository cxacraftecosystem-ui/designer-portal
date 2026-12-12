import { RgbaImage } from "@/lib/trace/engine/buffers";
import { cleanPhoto, type CleanPhotoOptions, type CleanPhotoReport } from "@/lib/trace/engine/cleanPhoto";
import * as Noise from "@/lib/trace/engine/noise";
import type { TraceParams } from "@/lib/trace/engine/params";
import { CancellationToken, edgeModelRegistry } from "@/lib/trace/engine/pipeline";
import { DenoiseMode, LEARNED } from "@/lib/trace/engine/spec.generated";
import { ORT_RUNTIME_BINARIES, type ArtifactFile, type ImageModelEntry, type ImageModelRole } from "@/lib/trace/models/catalogue";
import { completeName, defaultModelStore, sha256Hex, type ModelStore } from "@/lib/trace/models/download";
import { LearnedBudgetError, nafnetDenoise, probeDenoise, type DenoiseProbe } from "@/lib/trace/models/nafnet";
import { modelBackend, modelGateRefusal, probeDevice, type DeviceProbe } from "@/lib/trace/models/probe";
import { createImageModelSession, sessionRunner, type ImageModelSession } from "@/lib/trace/models/runtime";
import { learnedEntry, wantsLearnedEdges } from "@/lib/trace/models/offer";
import { teedEdgeModel } from "@/lib/trace/models/teed";

export type LearnedDenoiseRecord = {
  method: string;
  modelId: string;
  fileName: string;
  sha256: string;
  backend: "webgpu" | "wasm";
  tile: number;
  overlap: number;
  tiles: number;
  firstTileMs: number;
  estimateMs: number;
  budgetMs: number;
  millis: number;
};

export type LearnedCleanPhotoReport = CleanPhotoReport & {
  learnedDenoise: LearnedDenoiseRecord | null;
  learnedDenoiseSkipped: "BUDGET" | "UNAVAILABLE" | null;
};

async function readVerified(entry: ArtifactFile, store: ModelStore): Promise<Uint8Array | null> {
  const bytes = await store.read(completeName(entry));
  if (!bytes || bytes.byteLength !== entry.bytes) return null;
  return (await sha256Hex(bytes)) === entry.sha256 ? bytes : null;
}

const sessions = new Map<string, Promise<ImageModelSession | null>>();

let deviceProbe: Promise<DeviceProbe> | null = null;

function device(): Promise<DeviceProbe> {
  deviceProbe ??= probeDevice();
  return deviceProbe;
}

async function openSession(entry: ImageModelEntry, store: ModelStore): Promise<ImageModelSession | null> {
  const probe = await device();
  if (modelGateRefusal(entry, probe) !== null) return null;
  const binary = await readVerified(ORT_RUNTIME_BINARIES[modelBackend(entry, probe)], store);
  const model = binary ? await readVerified(entry, store) : null;
  if (!binary || !model) return null;
  return createImageModelSession(entry, model, probe, binary);
}

export function learnedSession(role: ImageModelRole, store: ModelStore = defaultModelStore()): Promise<ImageModelSession | null> {
  const entry = learnedEntry(role);
  let session = sessions.get(entry.artifactId);
  if (!session) {
    session = openSession(entry, store).catch(() => null);
    sessions.set(entry.artifactId, session);
    void session.then((opened) => {
      if (!opened) sessions.delete(entry.artifactId);
    });
  }
  return session;
}

export async function prepareLearnedEdges(params: TraceParams, token: CancellationToken, store?: ModelStore): Promise<boolean> {
  if (!wantsLearnedEdges(params)) return false;
  const session = await learnedSession("edge", store);
  edgeModelRegistry.clear();
  if (!session) return false;
  edgeModelRegistry.register(teedEdgeModel(sessionRunner(session), () => token.throwIfCancelled()));
  return true;
}

export async function probeLearnedDenoise(width: number, height: number, store?: ModelStore): Promise<DenoiseProbe | null> {
  const session = await learnedSession("denoise", store);
  if (!session) return null;
  return probeDenoise(width, height, sessionRunner(session), LEARNED.denoise.budgetWebMs);
}

function skipped(image: RgbaImage, options: CleanPhotoOptions, reason: "BUDGET" | "UNAVAILABLE"): { image: RgbaImage; report: LearnedCleanPhotoReport } {
  const classical = cleanPhoto(image, options);
  return { image: classical.image, report: { ...classical.report, learnedDenoise: null, learnedDenoiseSkipped: reason } };
}

export async function learnedCleanPhoto(
  image: RgbaImage,
  options: CleanPhotoOptions,
  token: CancellationToken,
  onTile?: (done: number, total: number) => void,
  store?: ModelStore
): Promise<{ image: RgbaImage; report: LearnedCleanPhotoReport }> {
  const session = await learnedSession("denoise", store);
  if (!session) return skipped(image, options, "UNAVAILABLE");
  const budgetMs = LEARNED.denoise.budgetWebMs;
  let denoised;
  try {
    denoised = await nafnetDenoise(image, sessionRunner(session), {
      check: () => token.throwIfCancelled(),
      onTile,
      budgetMs
    });
  } catch (err) {
    if (err instanceof LearnedBudgetError) return skipped(image, options, "BUDGET");
    throw err;
  }
  const before = Noise.estimate(image);
  const finished = cleanPhoto(denoised.image, { ...options, mode: DenoiseMode.NONE, deblock: false }, token);
  const entry = session.entry;
  return {
    image: finished.image,
    report: {
      ...finished.report,
      sigmaY_before: before.sigmaY,
      sigmaCb: before.sigmaCb,
      sigmaCr: before.sigmaCr,
      learnedDenoise: {
        method: LEARNED.denoise.method,
        modelId: entry.artifactId,
        fileName: entry.fileName,
        sha256: entry.sha256,
        backend: session.backend,
        tile: LEARNED.denoise.tile,
        overlap: LEARNED.denoise.overlap,
        tiles: denoised.tiles,
        firstTileMs: Math.round(denoised.firstTileMs),
        estimateMs: Math.round(denoised.estimateMs),
        budgetMs,
        millis: Math.round(denoised.millis)
      },
      learnedDenoiseSkipped: null
    }
  };
}
