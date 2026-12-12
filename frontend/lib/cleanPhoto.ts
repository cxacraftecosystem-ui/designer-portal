import type { CleanPhotoEngine, CleanPhotoReport, CleanedPhotoFile } from "@/lib/cleanPhotoEngine";
import { recordingFilename } from "@/lib/naming";
import type { MediaDerivationUpload, MediaFile } from "@/lib/types";

export const CLEAN_PHOTO_METHOD = "CLEAN_PHOTO" as const;

export const CLEAN_PHOTO_ACTION = "Clean photo";

export const CLEANED_COPY_LABEL = "Cleaned copy";

export const ORIGINAL_LABEL = "Original";

export const EVEN_OUT_LIGHTING_LABEL = "Even out lighting";

export const CLEANED_PHOTO_WHAT = "Cleaned-Photo";

export const CLEANED_PHOTO_EXTENSION = "jpg";

export const CLEANED_PHOTO_MIME = "image/jpeg";

export const CLEAN_PHOTO_OFFLINE = "You're offline. Save again when you reconnect.";

export const CLEAN_PHOTO_UNAVAILABLE = "Couldn't start the photo cleaner. Check your connection and try again.";

type DerivationFields = Pick<MediaFile, "derivedFromId" | "derivedCopyIds">;

export function isCleanedCopy(media: Pick<MediaFile, "derivedFromId">): boolean {
  return typeof media.derivedFromId === "string" && media.derivedFromId.trim() !== "";
}

export function cleanedCopyIdOf(media: Pick<MediaFile, "derivedCopyIds">): string | null {
  const ids = Array.isArray(media.derivedCopyIds) ? media.derivedCopyIds : [];
  const first = ids.find((id) => typeof id === "string" && id.trim() !== "");
  return first ?? null;
}

export function mayCleanPhoto(media: Pick<MediaFile, "mediaType" | "mimeType" | "url" | "derivedFromId">): boolean {
  const isImage = media.mediaType === "IMAGE" || (media.mimeType ?? "").toLowerCase().startsWith("image/");
  return isImage && Boolean(media.url) && !isCleanedCopy(media);
}

export type CleanPhotoOffer = { readonly visible: boolean; readonly evenLighting: boolean };

export function cleanPhotoOffer(
  engine: CleanPhotoEngine | null,
  media: Pick<MediaFile, "mediaType" | "mimeType" | "url" | "derivedFromId">
): CleanPhotoOffer {
  const visible = mayCleanPhoto(media);
  return { visible, evenLighting: visible && typeof engine?.cleanPhotoFile === "function" && engine.evenLighting === true };
}

export function cleanPhotoOptions(offer: CleanPhotoOffer, evenLighting: boolean): { evenLighting: boolean } {
  return { evenLighting: offer.evenLighting && evenLighting };
}

export function cleanPhotoDerivation(report: CleanPhotoReport & { readonly learnedDenoise?: unknown }): MediaDerivationUpload {
  const { learnedDenoise, ...rest } = report;
  const params = learnedDenoise === undefined ? { ...report.params } : { ...report.params, learnedDenoise };
  return { ...rest, method: CLEAN_PHOTO_METHOD, params };
}

const ENTITY_BY_LINK: Readonly<Record<string, string>> = {
  artisan: "Artisan",
  product: "Product",
  tool: "Tool",
  process: "Process",
  workshop: "Workshop",
  designworkshop: "Workshop",
  questionnaire: "Interview"
};

export function cleanedCopyEntity(original: Pick<MediaFile, "linkedRecordType" | "designWorkshopId">): string | null {
  const tag = (original.linkedRecordType ?? "").trim().toLowerCase();
  const mapped = ENTITY_BY_LINK[tag];
  if (mapped) return mapped;
  return original.designWorkshopId ? "Workshop" : null;
}

export function cleanedCopyFileName(
  original: Pick<MediaFile, "linkedRecordType" | "designWorkshopId" | "recordedAt">,
  now: Date = new Date()
): string {
  return recordingFilename(cleanedCopyEntity(original), CLEANED_PHOTO_EXTENSION, {
    capturedAt: original.recordedAt || now,
    what: CLEANED_PHOTO_WHAT
  });
}

export type CleanedCopyUpload = {
  file: File;
  derivedFromId: string;
  derivation: MediaDerivationUpload;
  linkedRecordType: string | null;
  linkedRecordId: string | null;
  designWorkshopId: string | null;
  caption?: string;
  recordedAt?: string;
  recordedTimezone?: string;
};

export function cleanedCopyUpload(
  original: Pick<
    MediaFile,
    "id" | "linkedRecordType" | "linkedRecordId" | "designWorkshopId" | "caption" | "recordedAt" | "recordedTimezone"
  >,
  cleaned: Pick<CleanedPhotoFile, "blob" | "report">,
  now: Date = new Date()
): CleanedCopyUpload {
  const name = cleanedCopyFileName(original, now);
  const file = new File([cleaned.blob], name, { type: CLEANED_PHOTO_MIME, lastModified: now.getTime() });
  const caption = original.caption?.trim();
  return {
    file,
    derivedFromId: original.id,
    derivation: cleanPhotoDerivation(cleaned.report),
    linkedRecordType: original.linkedRecordType ?? null,
    linkedRecordId: original.linkedRecordId ?? null,
    designWorkshopId: original.designWorkshopId ?? null,
    ...(caption ? { caption } : {}),
    ...(original.recordedAt ? { recordedAt: original.recordedAt } : {}),
    ...(original.recordedTimezone ? { recordedTimezone: original.recordedTimezone } : {})
  };
}

export function noiseLine(before: number, after: number): string {
  const fmt = (value: number) => (Math.abs(value) >= 10 ? value.toFixed(0) : value.toFixed(1));
  return `Noise ${fmt(before)} → ${fmt(after)}`;
}

export function besideOriginals<T extends { id: string } & Partial<DerivationFields>>(items: readonly T[]): T[] {
  const present = new Set(items.map((item) => item.id));
  const copiesOf = new Map<string, T[]>();
  for (const item of items) {
    const parent = item.derivedFromId?.trim();
    if (parent && parent !== item.id && present.has(parent)) {
      const list = copiesOf.get(parent);
      if (list) list.push(item);
      else copiesOf.set(parent, [item]);
    }
  }
  if (copiesOf.size === 0) return items.slice();
  const placed = new Set<string>();
  const out: T[] = [];
  const place = (item: T) => {
    if (placed.has(item.id)) return;
    placed.add(item.id);
    out.push(item);
    for (const copy of copiesOf.get(item.id) ?? []) place(copy);
  };
  for (const item of items) {
    const parent = item.derivedFromId?.trim();
    if (parent && parent !== item.id && present.has(parent)) continue;
    place(item);
  }
  for (const item of items) place(item);
  return out;
}
