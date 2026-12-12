import { readFileSync } from "node:fs";
import { join } from "node:path";

import { expect, test } from "@playwright/test";

import {
  CLEANED_COPY_LABEL,
  CLEANED_PHOTO_MIME,
  EVEN_OUT_LIGHTING_LABEL,
  besideOriginals,
  cleanPhotoDerivation,
  cleanPhotoOffer,
  cleanPhotoOptions,
  cleanedCopyEntity,
  cleanedCopyFileName,
  cleanedCopyIdOf,
  cleanedCopyUpload,
  isCleanedCopy,
  mayCleanPhoto,
  noiseLine
} from "@/lib/cleanPhoto";
import { learnedDenoiseMounted } from "@/components/sketches/upload/learnedModels";
import type { CleanPhotoEngine, CleanPhotoReport } from "@/lib/cleanPhotoEngine";
import type { MediaFile } from "@/lib/types";

const FRONTEND = join(__dirname, "..");

function read(...parts: string[]): string {
  return readFileSync(join(FRONTEND, ...parts), "utf8");
}

const REPORT: CleanPhotoReport = {
  method: "CLEAN_PHOTO",
  engineVersion: "1.1.0",
  params: {
    mode: "AUTO",
    strength: 1,
    deblock: true,
    evenLighting: false,
    appliedMode: "BILATERAL",
    effectiveSigma: 11.84
  },
  sigmaY_before: 11.84,
  sigmaY_after: 3.12,
  sigmaCb: 4.2,
  sigmaCr: 3.9,
  blockiness: 1.42,
  deblocked: true,
  flattened: false,
  width: 4000,
  height: 3000
};

function engine(evenLighting: boolean): CleanPhotoEngine {
  return {
    evenLighting,
    cleanPhotoFile: async () => ({ blob: new Blob([new Uint8Array([0xff, 0xd8])], { type: "image/jpeg" }), report: REPORT, width: 4000, height: 3000 })
  };
}

const ORIGINAL: MediaFile = {
  id: "orig-1",
  originalFilename: "DesignWorkshop_Product_2026-06-22_1043_Photo_03.jpg",
  mediaType: "IMAGE",
  mimeType: "image/jpeg",
  sizeBytes: 1000,
  objectKey: "media/u/abc/x.jpg",
  url: "https://bucket.example/x.jpg",
  caption: "  Indigo saree  ",
  linkedRecordType: "product",
  linkedRecordId: "prod-9",
  designWorkshopId: "dw-2",
  recordedAt: "2026-06-22T05:13:00Z",
  recordedTimezone: "Asia/Kolkata",
  status: "APPROVED",
  createdAt: "2026-06-22T05:20:00Z",
  derivedFromId: null,
  derivedCopyIds: []
};

test("the cleaned copy is named through the naming helper with Cleaned-Photo and .jpg", () => {
  expect(cleanedCopyFileName(ORIGINAL)).toBe("DesignWorkshop_Product_2026-06-22_1043_Cleaned-Photo.jpg");
  expect(cleanedCopyEntity({ linkedRecordType: "questionnaire", designWorkshopId: null })).toBe("Interview");
  expect(cleanedCopyEntity({ linkedRecordType: "media", designWorkshopId: "dw" })).toBe("Workshop");
  expect(cleanedCopyEntity({ linkedRecordType: "craft", designWorkshopId: null })).toBeNull();
  const unlinked = cleanedCopyFileName(
    { linkedRecordType: null, designWorkshopId: null, recordedAt: null },
    new Date("2026-12-11T08:00:00Z")
  );
  expect(unlinked).toBe("DesignWorkshop_2026-12-11_1330_Cleaned-Photo.jpg");
});

test("Save uploads a new JPEG that points at the original and carries the provenance", async () => {
  const blob = new Blob([new Uint8Array([0xff, 0xd8])], { type: "image/jpeg" });
  const upload = cleanedCopyUpload(ORIGINAL, { blob, report: REPORT }, new Date("2026-12-11T08:00:00Z"));
  expect(upload.derivedFromId).toBe("orig-1");
  expect(upload.derivation).toEqual(REPORT);
  expect(JSON.parse(JSON.stringify(upload.derivation))).toEqual(REPORT);
  expect(upload.file.type).toBe(CLEANED_PHOTO_MIME);
  expect(upload.file.name).toBe("DesignWorkshop_Product_2026-06-22_1043_Cleaned-Photo.jpg");
  expect(new Uint8Array(await upload.file.arrayBuffer())).toEqual(new Uint8Array([0xff, 0xd8]));
  expect(upload.linkedRecordType).toBe("product");
  expect(upload.linkedRecordId).toBe("prod-9");
  expect(upload.designWorkshopId).toBe("dw-2");
  expect(upload.caption).toBe("Indigo saree");
  expect(upload.recordedAt).toBe("2026-06-22T05:13:00Z");
  expect(cleanPhotoDerivation(REPORT).params).not.toBe(REPORT.params);
});

test("labels: a copy is a Cleaned copy, an original with copies links to the newest", () => {
  expect(CLEANED_COPY_LABEL).toBe("Cleaned copy");
  expect(isCleanedCopy({ derivedFromId: "orig-1" })).toBe(true);
  expect(isCleanedCopy({ derivedFromId: null })).toBe(false);
  expect(isCleanedCopy({ derivedFromId: "  " })).toBe(false);
  expect(cleanedCopyIdOf({ derivedCopyIds: ["copy-2", "copy-1"] })).toBe("copy-2");
  expect(cleanedCopyIdOf({ derivedCopyIds: [] })).toBeNull();
  expect(cleanedCopyIdOf({})).toBeNull();
  expect(mayCleanPhoto(ORIGINAL)).toBe(true);
  expect(mayCleanPhoto({ ...ORIGINAL, derivedFromId: "x" })).toBe(false);
  expect(mayCleanPhoto({ ...ORIGINAL, url: null })).toBe(false);
  expect(mayCleanPhoto({ ...ORIGINAL, mediaType: "AUDIO", mimeType: "audio/mp4" })).toBe(false);
  expect(noiseLine(11.84, 3.12)).toBe("Noise 12 → 3.1");
});

test("a copy sits right after its original when both are listed, and stays put otherwise", () => {
  const rows = [
    { id: "copy-a", derivedFromId: "a" },
    { id: "b" },
    { id: "a" },
    { id: "copy-x", derivedFromId: "x" },
    { id: "copy-a2", derivedFromId: "a" }
  ];
  expect(besideOriginals(rows).map((row) => row.id)).toEqual(["b", "a", "copy-a", "copy-a2", "copy-x"]);
  const plain = [{ id: "1" }, { id: "2" }];
  expect(besideOriginals(plain)).toEqual(plain);
  expect(besideOriginals(plain)).not.toBe(plain);
});

test("the button shows on every original image, and the lighting switch only when the engine applies it", () => {
  expect(cleanPhotoOffer(null, ORIGINAL)).toEqual({ visible: true, evenLighting: false });
  expect(cleanPhotoOffer(engine(false), ORIGINAL)).toEqual({ visible: true, evenLighting: false });
  expect(cleanPhotoOffer(engine(true), ORIGINAL)).toEqual({ visible: true, evenLighting: true });
  expect(cleanPhotoOffer(engine(true), { ...ORIGINAL, derivedFromId: "orig-0" })).toEqual({ visible: false, evenLighting: false });
  expect(cleanPhotoOffer({ evenLighting: true } as unknown as CleanPhotoEngine, ORIGINAL)).toEqual({
    visible: true,
    evenLighting: false
  });
});

test("Even out lighting reaches the engine only when the engine applies it", () => {
  expect(EVEN_OUT_LIGHTING_LABEL).toBe("Even out lighting");
  expect(cleanPhotoOptions({ visible: true, evenLighting: false }, true)).toEqual({ evenLighting: false });
  expect(cleanPhotoOptions({ visible: true, evenLighting: true }, true)).toEqual({ evenLighting: true });
  expect(cleanPhotoOptions({ visible: true, evenLighting: true }, false)).toEqual({ evenLighting: false });
});

test("the page bundle never imports the engine: the seam is the one door, and it is lazy", () => {
  const seam = read("lib", "cleanPhotoEngine.ts");
  expect(seam).not.toMatch(/^import (?!type)[^;]*from\s+["']@\/lib\/trace/m);
  expect(seam).toContain("export function loadCleanPhoto(): Promise<CleanPhotoEngine | null>");
  expect(seam).toContain('await import("@/lib/trace/cleanPhotoClient")');
  const panel = read("components", "media", "CleanPhotoPanel.tsx");
  expect(panel).toContain("loadCleanPhoto()");
  expect(panel).toContain("ready.cleanPhotoFile(source, cleanPhotoOptions(offer, flatten), control.signal)");
  for (const page of [
    ["app", "(protected)", "media", "page.tsx"],
    ["app", "(protected)", "media", "[id]", "page.tsx"],
    ["components", "records", "RecordView.tsx"],
    ["components", "media", "CleanedCopyChips.tsx"],
    ["components", "media", "CleanPhotoPanel.tsx"],
    ["lib", "cleanPhoto.ts"]
  ]) {
    expect(read(...page), page.join("/")).not.toMatch(/lib\/trace/);
  }
});

test("Learned denoise is mounted beside Even out lighting, off until chosen, and draws nothing when the spec withdraws it", () => {
  expect(learnedDenoiseMounted()).toBe(true);
  expect(learnedDenoiseMounted(false)).toBe(false);
  const panel = read("components", "media", "CleanPhotoPanel.tsx");
  const lighting = panel.indexOf('testId="clean-photo-flatten"');
  const option = panel.indexOf("<LearnedDenoiseOption");
  expect(lighting).toBeGreaterThan(-1);
  expect(option).toBeGreaterThan(lighting);
  expect(panel).toContain("const learnedMounted = learnedDenoiseMounted();");
  expect(panel).toContain("const [learned, setLearned] = useState(false);");
  expect(panel).toMatch(/\{learnedMounted \? \(\s*<LearnedDenoiseOption/);
  expect(panel).toContain("if (!eligible || !learnedMounted || !media.url) return;");
  expect(panel).toContain("const runLearned = learnedMounted && learned && learnedOffered;");
  const optionSource = read("components", "media", "LearnedDenoiseOption.tsx");
  expect(optionSource).toContain("if (model.offer === null) return null;");
});

test("a learned clean keeps its model record in the copy's provenance settings", () => {
  const record = { method: "NAFNET_SIDD_WIDTH32", modelId: "nafnet-sidd-width32-opset17", sha256: "ab".repeat(32) };
  const learned = cleanPhotoDerivation({ ...REPORT, learnedDenoise: record });
  expect((learned.params as Record<string, unknown>).learnedDenoise).toEqual(record);
  expect(learned).not.toHaveProperty("learnedDenoise");
  expect(cleanPhotoDerivation(REPORT).params).not.toHaveProperty("learnedDenoise");
});
