"use client";

import { useBadges } from "@/components/hooks/useBadges";
import { patchBadges, refreshBadges } from "@/lib/badges";

export function setUnreadNotificationCount(value: number) {
  if (!Number.isFinite(value) || value < 0) return;
  patchBadges({ unreadNotifications: value });
}

export async function refreshUnreadNotificationCount(): Promise<void> {
  await refreshBadges({ fresh: true });
}

export function useUnreadNotificationCount(enabled: boolean): number {
  return useBadges(enabled)?.unreadNotifications ?? 0;
}
