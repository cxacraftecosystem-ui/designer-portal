import { ApiError, apiFetch } from "@/lib/api";
import type { PendingAccessCount } from "@/lib/accessRoster";
import type { Preferences } from "@/lib/preferences";

export const BADGES_PATH = "/badges";
export const BADGES_FRESH_PATH = `${BADGES_PATH}?fresh=1`;
export const BADGES_FRESH_FOR_MS = 30_000;
export const BADGES_POLL_MS = 120_000;

export type Badges = {
  unreadNotifications: number;
  openTasks: number | null;
  pendingAccess: PendingAccessCount | null;
  awaitingApproval: { awaiting: number; toHandOn?: number } | null;
  awaitingInspection: { awaiting: number } | null;
  awaitingSanction: { awaiting: number } | null;
  preferences: Partial<Preferences> | null;
};

export const NO_BADGES: Badges = {
  unreadNotifications: 0,
  openTasks: null,
  pendingAccess: null,
  awaitingApproval: null,
  awaitingInspection: null,
  awaitingSanction: null,
  preferences: null
};

type Listener = () => void;

let current: Badges | null = null;
let owner: string | null = null;
let fetchedAt = 0;
let inFlight: Promise<Badges | null> | null = null;
let refused = false;
let watchers = 0;
let pollTimer: ReturnType<typeof setInterval> | null = null;
const listeners = new Set<Listener>();

function publish() {
  listeners.forEach((listener) => listener());
}

export function badgesSnapshot(): Badges | null {
  return current;
}

export function serverBadgesSnapshot(): Badges | null {
  return null;
}

export function subscribeBadges(listener: Listener): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

export function badgesRefused(): boolean {
  return refused;
}

export function badgesStale(now: number = Date.now()): boolean {
  return now - fetchedAt > BADGES_FRESH_FOR_MS;
}

export function adoptBadgeOwner(userId: string | null): void {
  if (owner === userId) return;
  owner = userId;
  current = null;
  fetchedAt = 0;
  refused = false;
  inFlight = null;
  publish();
  if (watchers > 0) startPolling();
}

export function refreshBadges(options: { fresh?: boolean } = {}): Promise<Badges | null> {
  if (!owner) return Promise.resolve(current);
  if (inFlight && !options.fresh) return inFlight;
  const asked = owner;
  const request = apiFetch<Badges>(options.fresh ? BADGES_FRESH_PATH : BADGES_PATH)
    .then((answer) => {
      if (owner !== asked || !answer || typeof answer !== "object") return current;
      current = { ...NO_BADGES, ...answer };
      fetchedAt = Date.now();
      refused = false;
      if (watchers > 0) startPolling();
      publish();
      return current;
    })
    .catch((error: unknown) => {
      if (owner === asked && error instanceof ApiError && error.status === 401) {
        refused = true;
        stopPolling();
      }
      return current;
    })
    .finally(() => {
      if (inFlight === request) inFlight = null;
    });
  inFlight = request;
  return request;
}

export function patchBadges(patch: Partial<Badges>): void {
  current = { ...(current ?? NO_BADGES), ...patch };
  publish();
}

function startPolling() {
  if (pollTimer !== null || refused || typeof window === "undefined") return;
  pollTimer = setInterval(() => {
    if (document.visibilityState === "visible") void refreshBadges();
  }, BADGES_POLL_MS);
}

function stopPolling() {
  if (pollTimer === null) return;
  clearInterval(pollTimer);
  pollTimer = null;
}

export function watchBadges(): () => void {
  watchers += 1;
  if (badgesStale()) void refreshBadges();
  startPolling();
  const onFocus = () => {
    if (badgesStale()) void refreshBadges();
  };
  window.addEventListener("focus", onFocus);
  return () => {
    watchers -= 1;
    window.removeEventListener("focus", onFocus);
    if (watchers === 0) stopPolling();
  };
}

export function badgePollRunning(): boolean {
  return pollTimer !== null;
}

export async function signedInPreferences(userId: string): Promise<Partial<Preferences> | null> {
  adoptBadgeOwner(userId);
  const badges = await refreshBadges();
  if (badges?.preferences) return badges.preferences;
  return apiFetch<Partial<Preferences>>("/preferences/me");
}
