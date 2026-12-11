"use client";

import { Download, X } from "lucide-react";

import { ActionGroup } from "@/components/ui/ActionGroup";
import { ProgressBar } from "@/components/ui/ProgressBar";

import { learnedPercent, learnedSizeLine } from "./learnedModels";
import type { LearnedModelState } from "./useLearnedModel";

export function LearnedModelDownload({ state, disabled }: { state: LearnedModelState; disabled?: boolean }) {
  const { offer, ready, progress, failed, download, cancel } = state;
  if (offer === null || ready) return null;
  const busy = progress !== null;
  return (
    <div
      className="mt-2 grid gap-2 rounded-md border border-line-200 bg-surface-50 p-3"
      data-testid={`learned-${offer.role}-download`}
    >
      <div className="flex min-w-0 flex-wrap items-center justify-between gap-x-3 gap-y-2">
        <div className="min-w-0">
          <p className="text-sm font-medium text-ink-900">{offer.label}</p>
          <p className="text-xs tabular-nums text-ink-500" aria-live="polite">
            {learnedSizeLine(offer, progress, failed)}
          </p>
        </div>
        <ActionGroup inline align="end" className="ml-auto">
          {busy ? (
            <button type="button" className="field-button-secondary" onClick={cancel}>
              <X className="h-4 w-4" aria-hidden />
              Cancel
            </button>
          ) : (
            <button type="button" className="field-button" onClick={download} disabled={disabled}>
              <Download className="h-4 w-4" aria-hidden />
              {failed ? "Try again" : "Download"}
            </button>
          )}
        </ActionGroup>
      </div>
      {busy ? (
        <ProgressBar
          percent={learnedPercent(progress)}
          role="progressbar"
          aria-label={`${offer.label} download`}
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={Math.round(learnedPercent(progress))}
        />
      ) : null}
    </div>
  );
}
