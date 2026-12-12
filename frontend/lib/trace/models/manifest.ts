import { IMAGE_MODELS, type ArtifactFile, type ImageModelEntry } from "@/lib/trace/models/catalogue";

export const MODEL_ARTIFACTS_PATH = "/model-artifacts";

export type ListedFile = { fileName: string; url: string; bytes: number; sha256: string };

export type ListedArtifact = { artifactId: string; kind: string | null; files: ListedFile[] };

export type OfferedImageModel = { entry: ImageModelEntry; url: string };

export type OfferedFile<T extends ArtifactFile> = { entry: T; url: string };

const SHA256 = /^[0-9a-f]{64}$/;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isBareName(value: unknown): value is string {
  return typeof value === "string" && value.length > 0 && value !== "." && !value.includes("..") && !/[\/]/.test(value);
}

function parseFile(raw: unknown): ListedFile | null {
  if (!isRecord(raw) || raw.available === false) return null;
  const { fileName, url, bytes, sha256 } = raw;
  if (!isBareName(fileName) || typeof url !== "string" || url.length === 0) return null;
  if (typeof bytes !== "number" || !Number.isSafeInteger(bytes) || bytes <= 0) return null;
  if (typeof sha256 !== "string" || !SHA256.test(sha256)) return null;
  return { fileName, url, bytes, sha256 };
}

function parseArtifact(raw: unknown): ListedArtifact | null {
  if (!isRecord(raw) || raw.available === false || !isBareName(raw.artifactId) || !Array.isArray(raw.files)) return null;
  const files = raw.files.map(parseFile).filter((file): file is ListedFile => file !== null);
  if (files.length === 0) return null;
  return { artifactId: raw.artifactId, kind: typeof raw.kind === "string" ? raw.kind : null, files };
}

export function parseModelListing(body: unknown): ListedArtifact[] {
  const rows = Array.isArray(body) ? body : isRecord(body) && Array.isArray(body.artifacts) ? body.artifacts : [];
  const seen = new Set<string>();
  const out: ListedArtifact[] = [];
  for (const row of rows) {
    const parsed = parseArtifact(row);
    if (!parsed || seen.has(parsed.artifactId)) continue;
    seen.add(parsed.artifactId);
    out.push(parsed);
  }
  return out;
}

export function offeredImageModels(
  listing: readonly ListedArtifact[],
  catalogue: readonly ImageModelEntry[] = IMAGE_MODELS
): OfferedImageModel[] {
  return offeredFiles(listing, catalogue);
}

export function offeredFiles<T extends ArtifactFile>(listing: readonly ListedArtifact[], catalogue: readonly T[]): OfferedFile<T>[] {
  const out: OfferedFile<T>[] = [];
  for (const entry of catalogue) {
    const row = listing.find((artifact) => artifact.artifactId === entry.artifactId);
    if (!row || (row.kind !== null && row.kind !== "image")) continue;
    const file = row.files.find((candidate) => candidate.fileName === entry.fileName);
    if (!file || file.bytes !== entry.bytes || file.sha256 !== entry.sha256) continue;
    out.push({ entry, url: file.url });
  }
  return out;
}
