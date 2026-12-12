"use client";

import { useEffect } from "react";
import { QrCode } from "lucide-react";

import { FieldDialog } from "@/components/dialogs/FieldDialog";
import { deferredTool } from "@/components/designworkshop/deferredTool";
import { SCAN_COPY } from "@/lib/scanDispatch";

const ScanPanel = deferredTool<{ onDone?: () => void }>(
  () => import("@/components/scan/ScanPanel").then((module) => module.ScanPanel),
  { placeholder: () => <div aria-hidden className="min-h-40" /> }
);

type IdleWindow = Window & {
  requestIdleCallback?: (callback: () => void, options?: { timeout: number }) => number;
  cancelIdleCallback?: (handle: number) => void;
};

export function ScanSheet({ open, onClose }: { open: boolean; onClose: () => void }) {
  useEffect(() => {
    const idle = window as IdleWindow;
    if (!idle.requestIdleCallback) {
      const timer = window.setTimeout(() => void ScanPanel.preload(), 5000);
      return () => window.clearTimeout(timer);
    }
    const handle = idle.requestIdleCallback(() => void ScanPanel.preload(), { timeout: 15_000 });
    return () => idle.cancelIdleCallback?.(handle);
  }, []);

  return (
    <FieldDialog
      open={open}
      onClose={onClose}
      title={SCAN_COPY.scanACode}
      icon={<QrCode className="h-5 w-5" aria-hidden />}
      className="max-w-lg"
    >
      {open ? <ScanPanel onDone={onClose} /> : null}
    </FieldDialog>
  );
}
