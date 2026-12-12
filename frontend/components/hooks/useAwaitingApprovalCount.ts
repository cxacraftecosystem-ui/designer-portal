"use client";

import { useBadges } from "@/components/hooks/useBadges";
import { refreshBadges } from "@/lib/badges";

export async function refreshAwaitingApprovalCount(): Promise<void> {
  await refreshBadges({ fresh: true });
}

export function useAwaitingApprovalCount(enabled: boolean): number | null {
  const awaiting = useBadges(enabled)?.awaitingApproval?.awaiting;
  return typeof awaiting === "number" ? awaiting : null;
}
