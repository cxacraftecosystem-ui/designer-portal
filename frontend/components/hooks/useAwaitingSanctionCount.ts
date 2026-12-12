"use client";

import { useBadges } from "@/components/hooks/useBadges";
import { refreshBadges } from "@/lib/badges";

export async function refreshAwaitingSanctionCount(): Promise<void> {
  await refreshBadges({ fresh: true });
}

export function useAwaitingSanctionCount(enabled: boolean): number | null {
  const awaiting = useBadges(enabled)?.awaitingSanction?.awaiting;
  return typeof awaiting === "number" ? awaiting : null;
}
