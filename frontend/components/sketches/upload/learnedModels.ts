import { bytes } from "@/lib/format";
import { ENUM_OPTIONS, EdgeEngine, LEARNED } from "@/lib/trace/engine/spec.generated";
import type { TraceParams, TraceParamsInput } from "@/lib/trace/traceClient";
import type { ArtifactFile, ImageModelRole } from "@/lib/trace/models/catalogue";
import { offeredFiles, type ListedArtifact } from "@/lib/trace/models/manifest";
import { learnedDownloads, learnedEdgeOverrides, learnedEntry, wantsLearnedEdges } from "@/lib/trace/models/offer";
import { modelGateRefusal, type DeviceProbe } from "@/lib/trace/models/probe";
import type { DenoiseProbe } from "@/lib/trace/models/nafnet";

export type LearnedFile = { readonly entry: ArtifactFile; readonly url: string };

export type LearnedOffer = {
  readonly role: ImageModelRole;
  readonly label: string;
  readonly files: readonly LearnedFile[];
  readonly bytes: number;
};

export type LearnedDownloadProgress = { readonly received: number; readonly total: number };

export type LearnedDenoiseRecord = {
  readonly method: string;
  readonly modelId: string;
  readonly sha256: string;
  readonly backend: string | null;
};

export const LEARNED_EDGE_ENGINE: string = LEARNED.edge.option;

export const LEARNED_EDGE_CHOICE: string =
  ENUM_OPTIONS.EdgeEngine.find((option) => option.value === LEARNED_EDGE_ENGINE)?.label ?? LEARNED.edge.label;

export function learnedLabel(role: ImageModelRole): string {
  return role === "edge" ? LEARNED_EDGE_CHOICE : LEARNED.denoise.label;
}

export function learnedDenoiseMounted(offered: boolean = LEARNED.denoise.offered): boolean {
  return offered;
}

export function learnedOffer(
  role: ImageModelRole,
  listing: readonly ListedArtifact[] | null,
  probe: DeviceProbe | null,
  denoiseBeneficial: boolean = LEARNED.denoise.offered
): LearnedOffer | null {
  if (listing === null || probe === null) return null;
  if (role === "denoise" && !denoiseBeneficial) return null;
  if (modelGateRefusal(learnedEntry(role), probe) !== null) return null;
  const wanted = learnedDownloads(role, probe);
  const listed = offeredFiles(listing, wanted);
  if (listed.length !== wanted.length) return null;
  return {
    role,
    label: learnedLabel(role),
    files: listed,
    bytes: listed.reduce((sum, file) => sum + file.entry.bytes, 0)
  };
}

export function learnedSizeLine(offer: LearnedOffer, progress: LearnedDownloadProgress | null, failed: boolean): string {
  if (progress !== null) return `${bytes(progress.received)} of ${bytes(progress.total)}`;
  if (failed) return `Stopped · ${bytes(offer.bytes)}`;
  return `${bytes(offer.bytes)} download`;
}

export function learnedPercent(progress: LearnedDownloadProgress | null): number {
  if (progress === null || progress.total <= 0) return 0;
  return Math.max(0, Math.min(100, (progress.received / progress.total) * 100));
}

export function edgeEngineOptions<T extends { value: string; label: string }>(
  options: readonly T[],
  offer: LearnedOffer | null,
  ready: boolean
): { value: string; label: string }[] {
  const out = options.filter((option) => option.value !== LEARNED_EDGE_ENGINE).map((option) => ({ value: option.value, label: option.label }));
  if (offer !== null && offer.role === "edge" && ready) out.push({ value: LEARNED_EDGE_ENGINE, label: LEARNED_EDGE_CHOICE });
  return out;
}

export function learnedEdgePatch(): TraceParamsInput {
  const overrides = learnedEdgeOverrides();
  return { edge: { engine: overrides["edge.engine"], modelId: overrides["edge.modelId"] } } as TraceParamsInput;
}

export function edgeEngineValue(params: TraceParams, offer: LearnedOffer | null, ready: boolean): string {
  if (params.edge.engine !== EdgeEngine.MODEL) return params.edge.engine;
  return offer !== null && ready ? LEARNED_EDGE_ENGINE : EdgeEngine.FDOG;
}

const FELL_BACK = "engine ran instead";

export function learnedEdgesRan(result: { readonly appliedParams: TraceParams; readonly notes: readonly string[] }): boolean {
  return wantsLearnedEdges(result.appliedParams) && !result.notes.some((note) => note.includes(FELL_BACK));
}

export function learnedEdgeProvenance(result: { readonly appliedParams: TraceParams; readonly notes: readonly string[] }): string {
  if (!learnedEdgesRan(result)) return "";
  return ` Edges: ${LEARNED.edge.label}, ${LEARNED.edge.modelId}, SHA-256 ${LEARNED.edge.sha256}.`;
}

export function denoiseOffered(offer: LearnedOffer | null, ready: boolean, probe: DenoiseProbe | null): boolean {
  return offer !== null && offer.role === "denoise" && ready && probe !== null && probe.withinBudget;
}

export function denoiseEstimateLine(probe: DenoiseProbe): string {
  const seconds = Math.max(1, Math.round(probe.estimateMs / 1000));
  return `About ${seconds} s on this device`;
}

export function learnedDenoiseRecord(report: { readonly learnedDenoise?: unknown } | null | undefined): LearnedDenoiseRecord | null {
  const run = report?.learnedDenoise;
  if (typeof run !== "object" || run === null) return null;
  const { method, modelId, sha256, backend } = run as Record<string, unknown>;
  if (typeof method !== "string" || typeof modelId !== "string" || typeof sha256 !== "string") return null;
  return { method, modelId, sha256, backend: typeof backend === "string" ? backend : null };
}

export function learnedDenoiseProvenance(report: { readonly learnedDenoise?: unknown } | null | undefined): string {
  const record = learnedDenoiseRecord(report);
  if (record === null) return "";
  return `${LEARNED.denoise.label}: ${record.method}, ${record.modelId}, SHA-256 ${record.sha256}.`;
}
