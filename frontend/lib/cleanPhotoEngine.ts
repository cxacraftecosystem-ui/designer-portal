export type CleanPhotoFileOptions = {
  readonly strength?: number;
  readonly deblock?: boolean;
  readonly evenLighting?: boolean;
};

export type CleanPhotoParams = {
  readonly mode: string;
  readonly strength: number;
  readonly deblock: boolean;
  readonly evenLighting: boolean;
  readonly appliedMode: string;
  readonly effectiveSigma: number;
};

export type CleanPhotoReport = {
  readonly method: "CLEAN_PHOTO";
  readonly engineVersion: string;
  readonly params: CleanPhotoParams;
  readonly sigmaY_before: number;
  readonly sigmaY_after: number;
  readonly sigmaCb: number;
  readonly sigmaCr: number;
  readonly blockiness: number;
  readonly deblocked: boolean;
  readonly flattened: boolean;
  readonly width: number;
  readonly height: number;
};

export type CleanedPhotoFile = {
  readonly blob: Blob;
  readonly report: CleanPhotoReport;
  readonly width: number;
  readonly height: number;
};

export type CleanPhotoFile = (
  file: Blob,
  options?: CleanPhotoFileOptions,
  signal?: AbortSignal
) => Promise<CleanedPhotoFile>;

export type CleanPhotoEngine = {
  readonly cleanPhotoFile: CleanPhotoFile;
  readonly evenLighting: boolean;
};

let enginePromise: Promise<CleanPhotoEngine | null> | null = null;

async function importCleanPhotoEngine(): Promise<CleanPhotoEngine> {
  const client = await import("@/lib/trace/cleanPhotoClient");
  return { cleanPhotoFile: client.cleanPhotoFile, evenLighting: client.CLEAN_PHOTO_CAPABILITIES.evenLighting };
}

export function loadCleanPhoto(): Promise<CleanPhotoEngine | null> {
  if (enginePromise === null) {
    const started = importCleanPhotoEngine().catch(() => {
      if (enginePromise === started) enginePromise = null;
      return null;
    });
    enginePromise = started;
  }
  return enginePromise;
}
