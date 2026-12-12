import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";

import { expect, test } from "@playwright/test";

import {
  BADGES_FRESH_PATH,
  BADGES_PATH,
  NO_BADGES,
  adoptBadgeOwner,
  badgePollRunning,
  badgesRefused,
  badgesSnapshot,
  patchBadges,
  refreshBadges,
  signedInPreferences,
  watchBadges
} from "@/lib/badges";

import { installSessionCookie } from "./support/fakeSessionCookie";

const FRONTEND = join(__dirname, "..");
const CONTRACT = join(FRONTEND, "..", "shared", "badges-contract.json");
const realFetch = globalThis.fetch;
const realWindow = (globalThis as Record<string, unknown>).window;
const realDocument = (globalThis as Record<string, unknown>).document;

const ANSWER = {
  unreadNotifications: 4,
  openTasks: 2,
  pendingAccess: null,
  awaitingApproval: { awaiting: 1, toHandOn: 0 },
  awaitingInspection: null,
  awaitingSanction: null,
  preferences: { theme: "dark", reducedMotion: false, largerText: false, highContrast: false }
};

let owners = 0;

function freshOwner(): string {
  owners += 1;
  const id = `user-${owners}`;
  adoptBadgeOwner(id);
  return id;
}

function serve(answer: (url: string) => { status: number; body?: unknown }) {
  const asked: string[] = [];
  (globalThis as Record<string, unknown>).fetch = async (input: RequestInfo | URL) => {
    const url = String(input);
    asked.push(url);
    const reply = answer(url);
    return new Response(reply.body === undefined ? "" : JSON.stringify(reply.body), {
      status: reply.status,
      headers: { "content-type": "application/json" }
    });
  };
  return asked;
}

test.beforeEach(() => {
  installSessionCookie("a-perfectly-good-token");
  (globalThis as Record<string, unknown>).window = {
    location: { pathname: "/dashboard", search: "", protocol: "http:", assign: () => undefined, replace: () => undefined },
    addEventListener: () => undefined,
    removeEventListener: () => undefined
  };
  (globalThis as Record<string, unknown>).document = { visibilityState: "visible", cookie: "" };
});

test.afterEach(() => {
  adoptBadgeOwner(null);
  globalThis.fetch = realFetch;
  (globalThis as Record<string, unknown>).window = realWindow;
  (globalThis as Record<string, unknown>).document = realDocument;
});

test("every badge and count arrives in one call, shared by everybody who asks at once", async () => {
  const asked = serve(() => ({ status: 200, body: ANSWER }));
  freshOwner();
  const [a, b, c] = await Promise.all([refreshBadges(), refreshBadges(), refreshBadges()]);
  expect(asked.filter((url) => url.endsWith(BADGES_PATH))).toHaveLength(1);
  expect(a).toEqual(ANSWER);
  expect(b).toBe(a);
  expect(c).toBe(a);
  expect(badgesSnapshot()?.openTasks).toBe(2);
});

test("a correction after the reader's own action asks past the server's cache", async () => {
  const asked = serve(() => ({ status: 200, body: ANSWER }));
  freshOwner();
  await refreshBadges({ fresh: true });
  expect(asked.some((url) => url.endsWith(BADGES_FRESH_PATH))).toBe(true);
});

test("a dead session stops the poll, and a later answer starts it again", async () => {
  let status = 401;
  serve(() => ({ status, body: status === 200 ? ANSWER : { detail: "Not signed in" } }));
  freshOwner();
  const stop = watchBadges();
  try {
    await refreshBadges();
    expect(badgesRefused()).toBe(true);
    expect(badgePollRunning()).toBe(false);
    status = 200;
    await refreshBadges();
    expect(badgesRefused()).toBe(false);
    expect(badgePollRunning()).toBe(true);
  } finally {
    stop();
  }
  expect(badgePollRunning()).toBe(false);
});

test("a failed call leaves the badges absent rather than broken", async () => {
  serve(() => ({ status: 500, body: { detail: "boom" } }));
  freshOwner();
  expect(await refreshBadges()).toBeNull();
  expect(badgesSnapshot()).toBeNull();
});

test("another account's badges are never shown to the next one", async () => {
  serve(() => ({ status: 200, body: ANSWER }));
  freshOwner();
  await refreshBadges();
  expect(badgesSnapshot()).not.toBeNull();
  freshOwner();
  expect(badgesSnapshot()).toBeNull();
});

test("the notifications page can correct the unread count before the first answer", () => {
  freshOwner();
  patchBadges({ unreadNotifications: 7 });
  expect(badgesSnapshot()).toEqual({ ...NO_BADGES, unreadNotifications: 7 });
});

test("the signed-in preferences come from the badge call, with the old read as the fallback", async () => {
  const asked = serve((url) => (url.endsWith(BADGES_PATH) ? { status: 503, body: {} } : { status: 200, body: { theme: "light" } }));
  owners += 1;
  expect(await signedInPreferences(`user-${owners}`)).toEqual({ theme: "light" });
  expect(asked.some((url) => url.endsWith("/preferences/me"))).toBe(true);
  const second = serve(() => ({ status: 200, body: ANSWER }));
  owners += 1;
  expect(await signedInPreferences(`user-${owners}`)).toEqual(ANSWER.preferences);
  expect(second.some((url) => url.endsWith("/preferences/me"))).toBe(false);
});

test("the store reads exactly the keys the shared badge contract names", () => {
  test.skip(!existsSync(CONTRACT), "the shared contract lands with the backend endpoint");
  const contract = JSON.parse(readFileSync(CONTRACT, "utf8")) as Record<string, unknown>;
  const keys = (contract.keys ?? contract.responseKeys) as string[];
  expect([...keys].sort()).toEqual(Object.keys(NO_BADGES).sort());
});
