"use client";

import { useBadges } from "@/components/hooks/useBadges";
import { refreshBadges } from "@/lib/badges";

export async function refreshOpenTaskCount(): Promise<void> {
  await refreshBadges({ fresh: true });
}

export function useOpenTaskCount(enabled: boolean): number | null {
  return useBadges(enabled)?.openTasks ?? null;
}
