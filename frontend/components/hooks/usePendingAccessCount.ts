"use client";

import { useBadges } from "@/components/hooks/useBadges";
import type { PendingAccessCount } from "@/lib/accessRoster";
import { refreshBadges } from "@/lib/badges";

export async function refreshPendingAccessCount(): Promise<void> {
  await refreshBadges({ fresh: true });
}

export function usePendingAccessCount(enabled: boolean): PendingAccessCount | null {
  return useBadges(enabled)?.pendingAccess ?? null;
}
