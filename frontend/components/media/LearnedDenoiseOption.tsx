"use client";

import { useEffect, useState } from "react";

import { LearnedModelDownload } from "@/components/sketches/upload/LearnedModelDownload";
import { denoiseEstimateLine, denoiseOffered, learnedLabel } from "@/components/sketches/upload/learnedModels";
import { useLearnedModel } from "@/components/sketches/upload/useLearnedModel";
import { ProgressBar } from "@/components/ui/ProgressBar";
import { Toggle } from "@/components/ui/Toggle";
import type { DenoiseProbe } from "@/lib/trace/models/nafnet";

import { probeLearnedDenoise, type LearnedCleanProgress } from "./learnedClean";

type Probed = { readonly key: string; readonly probe: DenoiseProbe | null };

export function LearnedDenoiseOption({
  width,
  height,
  checked,
  onChange,
  onOffered,
  disabled
}: {
  width: number | null;
  height: number | null;
  checked: boolean;
  onChange: (next: boolean) => void;
  onOffered?: (offered: boolean) => void;
  disabled?: boolean;
}) {
  const model = useLearnedModel("denoise", true);
  const [probed, setProbed] = useState<Probed | null>(null);
  const key = width !== null && height !== null ? `${width}x${height}` : "";
  const wantsProbe = model.offer !== null && model.ready && key !== "";

  useEffect(() => {
    if (!wantsProbe || width === null || height === null) return;
    const controller = new AbortController();
    probeLearnedDenoise(width, height, controller.signal).then(
      (probe) => setProbed({ key, probe }),
      () => {
        if (!controller.signal.aborted) setProbed({ key, probe: null });
      }
    );
    return () => controller.abort();
  }, [wantsProbe, key, width, height]);

  const probe = probed !== null && probed.key === key ? probed.probe : null;
  const offered = denoiseOffered(model.offer, model.ready, probe);

  useEffect(() => {
    onOffered?.(offered);
  }, [offered, onOffered]);

  if (model.offer === null) return null;
  if (!model.ready) return <LearnedModelDownload state={model} disabled={disabled} />;
  if (!offered || probe === null) return null;
  return (
    <Toggle
      label={learnedLabel("denoise")}
      description={denoiseEstimateLine(probe)}
      checked={checked}
      disabled={disabled}
      onChange={onChange}
      testId="learned-denoise-toggle"
    />
  );
}

export function LearnedCleanProgressBar({ progress }: { progress: LearnedCleanProgress | null }) {
  if (progress === null || progress.total <= 0) return null;
  const percent = (progress.done / progress.total) * 100;
  return (
    <div className="grid gap-1" data-testid="learned-denoise-progress">
      <p className="text-xs tabular-nums text-ink-500">
        Cleaning · {Math.round(percent)}%
      </p>
      <ProgressBar
        percent={percent}
        role="progressbar"
        aria-label={learnedLabel("denoise")}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={Math.round(percent)}
      />
    </div>
  );
}
