"use client";

import { useBadges } from "@/components/hooks/useBadges";
import { refreshBadges } from "@/lib/badges";

export async function refreshAwaitingInspectionCount(): Promise<void> {
  await refreshBadges({ fresh: true });
}

export function useAwaitingInspectionCount(enabled: boolean): number | null {
  const awaiting = useBadges(enabled)?.awaitingInspection?.awaiting;
  return typeof awaiting === "number" ? awaiting : null;
}
