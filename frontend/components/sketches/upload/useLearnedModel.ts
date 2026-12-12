"use client";

import { useCallback, useEffect, useRef, useState } from "react";

import { apiFetch } from "@/lib/api";
import type { ImageModelRole } from "@/lib/trace/models/catalogue";
import { completeName, defaultModelStore, downloadImageModel } from "@/lib/trace/models/download";
import { MODEL_ARTIFACTS_PATH, parseModelListing, type ListedArtifact } from "@/lib/trace/models/manifest";
import { probeDevice, type DeviceProbe } from "@/lib/trace/models/probe";

import { learnedOffer, type LearnedDownloadProgress, type LearnedFile, type LearnedOffer } from "./learnedModels";

export type LearnedModelState = {
  readonly offer: LearnedOffer | null;
  readonly ready: boolean;
  readonly progress: LearnedDownloadProgress | null;
  readonly failed: boolean;
  readonly download: () => void;
  readonly cancel: () => void;
};

let listingRequest: Promise<ListedArtifact[]> | null = null;
let probeRequest: Promise<DeviceProbe | null> | null = null;

function loadListing(): Promise<ListedArtifact[]> {
  if (listingRequest === null) {
    listingRequest = apiFetch<unknown>(MODEL_ARTIFACTS_PATH, {}, { redirectOn401: false }).then(parseModelListing, () => {
      listingRequest = null;
      return [];
    });
  }
  return listingRequest;
}

function loadProbe(): Promise<DeviceProbe | null> {
  if (probeRequest === null) probeRequest = probeDevice().catch(() => null);
  return probeRequest;
}

async function filesStored(files: readonly LearnedFile[]): Promise<boolean> {
  try {
    const store = defaultModelStore();
    for (const file of files) {
      if ((await store.size(completeName(file.entry))) !== file.entry.bytes) return false;
    }
    return true;
  } catch {
    return false;
  }
}

export function useLearnedModel(role: ImageModelRole, active: boolean): LearnedModelState {
  const [offer, setOffer] = useState<LearnedOffer | null>(null);
  const [ready, setReady] = useState(false);
  const [progress, setProgress] = useState<LearnedDownloadProgress | null>(null);
  const [failed, setFailed] = useState(false);
  const controllerRef = useRef<AbortController | null>(null);

  useEffect(() => {
    if (!active) return;
    let cancelled = false;
    void Promise.all([loadListing(), loadProbe()]).then(async ([listing, probe]) => {
      const next = learnedOffer(role, listing, probe);
      const stored = next === null ? false : await filesStored(next.files);
      if (cancelled) return;
      setOffer(next);
      setReady(stored);
    });
    return () => {
      cancelled = true;
    };
  }, [role, active]);

  useEffect(
    () => () => {
      controllerRef.current?.abort();
      controllerRef.current = null;
    },
    []
  );

  const download = useCallback(() => {
    if (offer === null || controllerRef.current !== null) return;
    const controller = new AbortController();
    controllerRef.current = controller;
    setFailed(false);
    setProgress({ received: 0, total: offer.bytes });
    void (async () => {
      const store = defaultModelStore();
      let finished = 0;
      try {
        for (const file of offer.files) {
          await downloadImageModel({
            entry: file.entry,
            url: file.url,
            store,
            signal: controller.signal,
            onProgress: ({ received }) => {
              if (!controller.signal.aborted) setProgress({ received: finished + received, total: offer.bytes });
            }
          });
          finished += file.entry.bytes;
        }
        if (!controller.signal.aborted) setReady(true);
      } catch {
        if (!controller.signal.aborted) setFailed(true);
      } finally {
        if (controllerRef.current === controller) controllerRef.current = null;
        if (!controller.signal.aborted) setProgress(null);
      }
    })();
  }, [offer]);

  const cancel = useCallback(() => {
    controllerRef.current?.abort();
    controllerRef.current = null;
    setProgress(null);
  }, []);

  return { offer: active ? offer : null, ready, progress, failed, download, cancel };
}
