"use client";

import { useEffect, useSyncExternalStore } from "react";

import { useAuth } from "@/components/AuthProvider";
import {
  adoptBadgeOwner,
  badgesSnapshot,
  serverBadgesSnapshot,
  subscribeBadges,
  watchBadges,
  type Badges
} from "@/lib/badges";

export function useBadges(enabled: boolean): Badges | null {
  const { user } = useAuth();
  const userId = user?.id ?? null;
  const badges = useSyncExternalStore(subscribeBadges, badgesSnapshot, serverBadgesSnapshot);

  useEffect(() => {
    if (!enabled || !userId) return;
    adoptBadgeOwner(userId);
    return watchBadges();
  }, [enabled, userId]);

  return enabled && userId ? badges : null;
}
