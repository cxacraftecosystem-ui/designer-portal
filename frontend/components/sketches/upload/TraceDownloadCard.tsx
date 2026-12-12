"use client";

import type { ReactNode } from "react";
import { Check, Download, Loader2, Ruler } from "lucide-react";

import { ActionGroup } from "@/components/ui/ActionGroup";

import { EXPORT_FORMATS, type ExportFormatId } from "./traceExport";

export interface TraceDownloadCardProps {
  sizeLabel: string;
  scaled: boolean;
  disabled: boolean;
  running: ExportFormatId | null;
  edited: boolean;
  saved: string | null;
  onDownload: (format: ExportFormatId) => void;
  onSetScale?: () => void;
  scalePanel?: ReactNode;
}

export function TraceDownloadCard({
  sizeLabel,
  scaled,
  disabled,
  running,
  edited,
  saved,
  onDownload,
  onSetScale,
  scalePanel
}: TraceDownloadCardProps) {
  return (
    <div className="mt-4 border-t border-line-200 pt-3" data-testid="trace-download-card">
      <span className="field-label">Download a copy to this device</span>
      <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1">
        <span
          data-testid="trace-export-size"
          className={
            scaled
              ? "inline-flex items-center gap-1.5 rounded-full border border-line-200 bg-card px-3 py-1 text-sm font-semibold tabular-nums text-ink-900"
              : "inline-flex items-center gap-1.5 rounded-full border border-line-200 bg-card px-3 py-1 text-sm font-medium text-ink-500"
          }
        >
          <Ruler className={scaled ? "h-4 w-4 shrink-0 text-purple-700 dark:text-purple-300" : "h-4 w-4 shrink-0"} aria-hidden />
          {sizeLabel}
        </span>
        {onSetScale ? (
          <button
            type="button"
            className="inline-flex min-h-10 items-center text-sm font-medium text-purple-700 underline-offset-4 hover:underline disabled:cursor-not-allowed disabled:opacity-60 dark:text-purple-300"
            disabled={disabled}
            onClick={onSetScale}
          >
            {scaled ? "Change scale" : "Set scale"}
          </button>
        ) : null}
      </div>
      {scalePanel ? <div className="mt-3">{scalePanel}</div> : null}
      <ActionGroup align="start" className="mt-3">
        {EXPORT_FORMATS.map((entry) => (
          <button
            key={entry.id}
            type="button"
            className="field-button-secondary"
            onClick={() => onDownload(entry.id)}
            disabled={disabled}
          >
            {running === entry.id ? (
              <Loader2 className="h-4 w-4 shrink-0 animate-spin" aria-hidden />
            ) : (
              <Download className="h-4 w-4 shrink-0" aria-hidden />
            )}
            {entry.download}
          </button>
        ))}
      </ActionGroup>
      <ul className="mt-3 grid gap-1 text-xs leading-5 text-ink-500">
        {EXPORT_FORMATS.map((entry) => (
          <li key={entry.id}>
            <span className="font-medium text-ink-700">{entry.label}</span> — {entry.hint}
          </li>
        ))}
      </ul>
      <p className="mt-2 max-w-prose text-xs leading-5 text-ink-500">
        Full-resolution copies for you. They aren&apos;t filed or uploaded — use “Add the line art” to attach.
      </p>
      <p className="mt-1 max-w-prose text-xs leading-5 text-ink-500">The trace is lost when you close this panel.</p>
      <p className="mt-1 max-w-prose text-xs leading-5 text-ink-500">PDF and EPS files name Offline Tracer as their creator.</p>
      {edited ? (
        <p className="mt-2 max-w-prose text-xs leading-5 text-amber-800 dark:text-amber-100">
          SVG, PDF and EPS record your crop and sharpening; PNG and DXF don&apos;t.
        </p>
      ) : null}
      <p aria-live="polite" aria-atomic="true" className="mt-1 text-xs leading-5 text-ink-500">
        {saved ? (
          <span className="flex items-start gap-2">
            <Check className="mt-0.5 h-3.5 w-3.5 shrink-0 text-success-600 dark:text-emerald-400" aria-hidden />
            <span>{saved}</span>
          </span>
        ) : null}
      </p>
    </div>
  );
}
