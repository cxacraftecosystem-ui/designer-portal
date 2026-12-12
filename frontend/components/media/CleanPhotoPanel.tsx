"use client";

import Link from "next/link";
import { useCallback, useEffect, useId, useRef, useState } from "react";
import { Loader2, Save, Sparkles } from "lucide-react";

import {
  HeldPostNotice,
  mediaWorkshopIds,
  useHeldPostRefusals,
  writesHeld
} from "@/components/designworkshop/HeldPostNotice";
import { learnedDenoiseMounted } from "@/components/sketches/upload/learnedModels";
import { ActionGroup } from "@/components/ui/ActionGroup";
import { Reveal1 } from "@/components/ui/reveal1";
import { REVEAL_PEEK_HOLD_MS } from "@/components/ui/reveal1Transform";
import { Toggle } from "@/components/ui/Toggle";
import {
  CLEAN_PHOTO_ACTION,
  CLEAN_PHOTO_OFFLINE,
  CLEAN_PHOTO_UNAVAILABLE,
  EVEN_OUT_LIGHTING_LABEL,
  ORIGINAL_LABEL,
  cleanPhotoOffer,
  cleanPhotoOptions,
  cleanedCopyUpload,
  mayCleanPhoto,
  noiseLine
} from "@/lib/cleanPhoto";
import { loadCleanPhoto, type CleanPhotoEngine, type CleanedPhotoFile } from "@/lib/cleanPhotoEngine";
import { uploadMediaFile } from "@/lib/media";
import { RECORD_VIEW_HREF } from "@/lib/recordView";
import type { MediaFile } from "@/lib/types";

import { cleanPhotoLearned, type LearnedCleanProgress } from "./learnedClean";
import { LearnedCleanProgressBar, LearnedDenoiseOption } from "./LearnedDenoiseOption";

const READ_FAILED = "Couldn't open this photo. Check your connection and try again.";
const CLEAN_FAILED = "Couldn't clean this photo. Try again.";
const SAVE_FAILED = "Couldn't save the cleaned copy. Try again.";
const WIPE_MAX_ZOOM = 6;

type Cleaned = { photo: CleanedPhotoFile; url: string };

type PhotoSize = { readonly width: number; readonly height: number };

function messageOf(error: unknown, fallback: string): string {
  return error instanceof Error && error.message.trim() ? error.message.trim() : fallback;
}

export function CleanPhotoPanel({ media, onSaved }: { media: MediaFile; onSaved?: (copy: MediaFile) => void }) {
  const eligible = mayCleanPhoto(media);
  const [engine, setEngine] = useState<CleanPhotoEngine | null>(null);
  const [flatten, setFlatten] = useState(false);
  const [learned, setLearned] = useState(false);
  const [learnedOffered, setLearnedOffered] = useState(false);
  const [photoSize, setPhotoSize] = useState<PhotoSize | null>(null);
  const [progress, setProgress] = useState<LearnedCleanProgress | null>(null);
  const [busy, setBusy] = useState<"cleaning" | "saving" | null>(null);
  const [cleaned, setCleaned] = useState<Cleaned | null>(null);
  const [saved, setSaved] = useState<MediaFile | null>(null);
  const [error, setError] = useState<string | null>(null);
  const abortRef = useRef<AbortController | null>(null);
  const urlRef = useRef<string | null>(null);
  const headingId = useId();
  const noticeId = useId();
  const workshopIds = mediaWorkshopIds(media);
  const heldFor = useHeldPostRefusals(workshopIds);
  const hold = heldFor(workshopIds);
  const offer = cleanPhotoOffer(engine, media);
  const learnedMounted = learnedDenoiseMounted();
  const runLearned = learnedMounted && learned && learnedOffered;

  useEffect(() => {
    if (!eligible) return;
    let cancelled = false;
    loadCleanPhoto()
      .then((loaded) => {
        if (!cancelled) setEngine(loaded);
      })
      .catch(() => {
        if (!cancelled) setEngine(null);
      });
    return () => {
      cancelled = true;
      abortRef.current?.abort();
    };
  }, [eligible]);

  useEffect(() => {
    if (!eligible || !learnedMounted || !media.url) return;
    let cancelled = false;
    const image = new Image();
    image.onload = () => {
      if (!cancelled && image.naturalWidth > 0 && image.naturalHeight > 0) {
        setPhotoSize({ width: image.naturalWidth, height: image.naturalHeight });
      }
    };
    image.src = media.url;
    return () => {
      cancelled = true;
      image.onload = null;
    };
  }, [eligible, learnedMounted, media.url]);

  useEffect(
    () => () => {
      if (urlRef.current) URL.revokeObjectURL(urlRef.current);
      urlRef.current = null;
    },
    []
  );

  const dropCleaned = useCallback(() => {
    if (urlRef.current) URL.revokeObjectURL(urlRef.current);
    urlRef.current = null;
    setCleaned(null);
  }, []);

  async function clean() {
    if (!media.url || busy !== null) return;
    const control = new AbortController();
    abortRef.current = control;
    dropCleaned();
    setSaved(null);
    setError(null);
    setBusy("cleaning");
    try {
      const ready = engine ?? (await loadCleanPhoto());
      if (!ready) throw new Error(CLEAN_PHOTO_UNAVAILABLE);
      if (!engine) setEngine(ready);
      if (control.signal.aborted) return;
      let source: Blob;
      try {
        const response = await fetch(media.url, { signal: control.signal });
        if (!response.ok) throw new Error(String(response.status));
        source = await response.blob();
      } catch {
        throw new Error(READ_FAILED);
      }
      if (control.signal.aborted) return;
      setProgress(null);
      const photo = runLearned
        ? await cleanPhotoLearned(source, cleanPhotoOptions(offer, flatten), control.signal, setProgress)
        : await ready.cleanPhotoFile(source, cleanPhotoOptions(offer, flatten), control.signal);
      if (control.signal.aborted) return;
      const url = URL.createObjectURL(photo.blob);
      urlRef.current = url;
      setCleaned({ photo, url });
    } catch (err) {
      if (control.signal.aborted) return;
      setError(messageOf(err, CLEAN_FAILED));
    } finally {
      if (abortRef.current === control) {
        abortRef.current = null;
        setBusy(null);
        setProgress(null);
      }
    }
  }

  function cancel() {
    const control = abortRef.current;
    abortRef.current = null;
    control?.abort();
    setBusy(null);
  }

  async function save() {
    if (!cleaned || busy !== null || writesHeld(hold)) return;
    if (typeof navigator !== "undefined" && navigator.onLine === false) {
      setError(CLEAN_PHOTO_OFFLINE);
      return;
    }
    setError(null);
    setBusy("saving");
    try {
      const copy = await uploadMediaFile(cleanedCopyUpload(media, cleaned.photo));
      dropCleaned();
      setSaved(copy);
      onSaved?.(copy);
    } catch (err) {
      setError(messageOf(err, SAVE_FAILED));
    } finally {
      setBusy(null);
    }
  }

  function chooseFlatten(next: boolean) {
    setFlatten(next);
    if (cleaned) dropCleaned();
  }

  function chooseLearned(next: boolean) {
    setLearned(next);
    if (cleaned) dropCleaned();
  }

  if (!offer.visible) return null;

  const held = writesHeld(hold);

  return (
    <section className="panel grid gap-3 p-4" aria-labelledby={headingId} data-testid="clean-photo-panel">
      <div className="grid gap-1">
        <h2 id={headingId} className="font-display text-lg font-bold text-ink-900">
          {CLEAN_PHOTO_ACTION}
        </h2>
        <p className="text-sm text-ink-500">Saves a less noisy copy. The original stays as it is.</p>
      </div>
      {offer.evenLighting ? (
        <Toggle
          label={EVEN_OUT_LIGHTING_LABEL}
          checked={flatten}
          onChange={chooseFlatten}
          disabled={busy !== null}
          testId="clean-photo-flatten"
        />
      ) : null}
      {learnedMounted ? (
        <LearnedDenoiseOption
          width={photoSize?.width ?? null}
          height={photoSize?.height ?? null}
          checked={learned}
          onChange={chooseLearned}
          onOffered={setLearnedOffered}
          disabled={busy !== null}
        />
      ) : null}
      {busy === "cleaning" && runLearned ? <LearnedCleanProgressBar progress={progress} /> : null}
      {cleaned ? (
        <div className="grid gap-2">
          <div
            className="mx-auto w-full"
            style={
              cleaned.photo.width > 0 && cleaned.photo.height > 0
                ? { maxWidth: `calc(62vh * ${(cleaned.photo.width / cleaned.photo.height).toFixed(4)})` }
                : undefined
            }
          >
            <Reveal1
              beforeImage={{ src: media.url as string, alt: "The original photo" }}
              afterImage={{ src: cleaned.url, alt: "The cleaned photo" }}
              beforeLabel={ORIGINAL_LABEL}
              afterLabel="Cleaned"
              initialPosition={50}
              ariaLabel="Original against cleaned"
              maxZoom={WIPE_MAX_ZOOM}
              peekHoldMs={REVEAL_PEEK_HOLD_MS}
              aspectRatio={cleaned.photo.width > 0 && cleaned.photo.height > 0 ? cleaned.photo.width / cleaned.photo.height : undefined}
            />
          </div>
          <p className="text-xs leading-5 text-ink-500">
            {noiseLine(cleaned.photo.report.sigmaY_before, cleaned.photo.report.sigmaY_after)}
            {cleaned.photo.report.flattened ? " · Lighting evened out" : ""}
          </p>
        </div>
      ) : null}
      <HeldPostNotice refusal={hold} id={noticeId} className="" />
      {error ? (
        <p role="alert" className="rounded-md border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-700">
          {error}
        </p>
      ) : null}
      {saved ? (
        <p role="status" className="text-sm text-ink-700">
          Saved as a cleaned copy.{" "}
          <Link href={RECORD_VIEW_HREF.media(saved.id)} className="font-semibold text-purple-700 hover:underline dark:text-purple-300">
            Open it
          </Link>
        </p>
      ) : null}
      <ActionGroup align="start">
        {busy === "cleaning" ? (
          <>
            <button type="button" className="field-button" disabled>
              <Loader2 className="h-4 w-4 animate-spin" aria-hidden />
              Cleaning…
            </button>
            <button type="button" className="field-button-secondary" onClick={cancel}>
              Cancel
            </button>
          </>
        ) : cleaned ? (
          <>
            <button
              type="button"
              className="field-button"
              onClick={() => void save()}
              disabled={busy === "saving" || held}
              aria-describedby={typeof hold === "string" ? noticeId : undefined}
              data-testid="clean-photo-save"
            >
              {busy === "saving" ? (
                <Loader2 className="h-4 w-4 animate-spin" aria-hidden />
              ) : (
                <Save className="h-4 w-4" aria-hidden />
              )}
              {busy === "saving" ? "Saving…" : "Save copy"}
            </button>
            <button type="button" className="field-button-secondary" onClick={dropCleaned} disabled={busy === "saving"}>
              Discard
            </button>
          </>
        ) : (
          <button type="button" className="field-button" onClick={() => void clean()} data-testid="clean-photo-run">
            <Sparkles className="h-4 w-4" aria-hidden />
            {CLEAN_PHOTO_ACTION}
          </button>
        )}
      </ActionGroup>
    </section>
  );
}
