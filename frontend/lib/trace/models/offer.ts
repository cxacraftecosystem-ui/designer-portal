import type { TraceParams } from "@/lib/trace/engine/params";
import { EdgeEngine, LEARNED } from "@/lib/trace/engine/spec.generated";
import { IMAGE_MODELS, ORT_RUNTIME_BINARIES, type ArtifactFile, type ImageModelEntry, type ImageModelRole } from "@/lib/trace/models/catalogue";
import { modelBackend, type DeviceProbe } from "@/lib/trace/models/probe";

export function learnedEntry(role: ImageModelRole): ImageModelEntry {
  const modelId = role === "edge" ? LEARNED.edge.modelId : LEARNED.denoise.modelId;
  const entry = IMAGE_MODELS.find((candidate) => candidate.artifactId === modelId);
  if (!entry) throw new Error(`the catalogue has no ${role} model`);
  return entry;
}

export function learnedDownloads(role: ImageModelRole, probe: DeviceProbe): ArtifactFile[] {
  const entry = learnedEntry(role);
  return [entry, ORT_RUNTIME_BINARIES[modelBackend(entry, probe)]];
}

export function learnedDownloadBytes(role: ImageModelRole, probe: DeviceProbe): number {
  return learnedDownloads(role, probe).reduce((sum, file) => sum + file.bytes, 0);
}

export function wantsLearnedEdges(params: TraceParams): boolean {
  return params.edge.engine === EdgeEngine.MODEL && params.edge.modelId === LEARNED.edge.modelId;
}

export function learnedEdgeOverrides(): { "edge.engine": string; "edge.modelId": string } {
  return { "edge.engine": LEARNED.edge.option, "edge.modelId": LEARNED.edge.modelId };
}
