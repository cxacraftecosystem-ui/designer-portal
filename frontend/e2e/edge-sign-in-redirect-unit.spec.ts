import { readdirSync, statSync } from "node:fs";
import { join } from "node:path";

import { expect, test } from "@playwright/test";
import { NextRequest } from "next/server";

import { config, proxy } from "@/proxy";
import { isSignedOutRoute } from "@/lib/session";
import {
  INSECURE_SESSION_COOKIE,
  INSECURE_SESSION_MARKER_COOKIE,
  SESSION_COOKIE,
  SESSION_MARKER_COOKIE
} from "@/lib/sessionCookie";

const PROTECTED = join(__dirname, "..", "app", "(protected)");
const SEGMENTS = readdirSync(PROTECTED).filter((name) => statSync(join(PROTECTED, name)).isDirectory());

function visit(url: string, cookie?: string, init: { method?: string; headers?: Record<string, string> } = {}) {
  const headers: Record<string, string> = { ...(init.headers ?? {}) };
  if (cookie) headers.cookie = cookie;
  return proxy(new NextRequest(url, { method: init.method ?? "GET", headers }));
}

test("every protected route, and only those, passes through the sign-in check", () => {
  const matcher = config.matcher as string[];
  expect(matcher).toContain("/api/:path*");
  const pages = matcher.filter((entry) => entry !== "/api/:path*");
  expect(pages.sort()).toEqual(SEGMENTS.map((name) => `/${name}/:path*`).sort());
  for (const entry of pages) expect(isSignedOutRoute(entry.replace("/:path*", "")), entry).toBe(false);
});

test("a protected page with no session cookie is sent to sign-in before any script, keeping the way back", () => {
  const answer = visit("https://portal.example/design-workshops/abc/stages/s1?tab=notes");
  expect(answer.status).toBe(307);
  const location = new URL(answer.headers.get("location") ?? "");
  expect(location.pathname).toBe("/login");
  expect(location.searchParams.get("next")).toBe("/design-workshops/abc/stages/s1?tab=notes");
});

test("the router's own cache-busting parameter never becomes part of the way back", () => {
  const answer = visit("https://portal.example/dashboard?_rsc=1x2y", undefined, { headers: { rsc: "1" } });
  expect(answer.status).toBe(307);
  expect(new URL(answer.headers.get("location") ?? "").searchParams.get("next")).toBe("/dashboard");
});

test("any session cookie, even an expired one, lets the page decide as it always has", () => {
  for (const cookie of [`${SESSION_COOKIE}=token`, `${SESSION_MARKER_COOKIE}=marker`]) {
    const answer = visit("https://portal.example/crafts", cookie);
    expect(answer.status, cookie).toBe(200);
    expect(answer.headers.get("x-middleware-next"), cookie).toBe("1");
  }
  for (const cookie of [`${INSECURE_SESSION_COOKIE}=token`, `${INSECURE_SESSION_MARKER_COOKIE}=marker`]) {
    const answer = visit("http://192.168.1.20:3000/crafts", cookie);
    expect(answer.headers.get("x-middleware-next"), cookie).toBe("1");
  }
  for (const cookie of [`${INSECURE_SESSION_MARKER_COOKIE}=marker`, `${SESSION_MARKER_COOKIE}=marker`]) {
    const answer = visit("http://localhost:3000/crafts", cookie);
    expect(answer.headers.get("x-middleware-next"), `${cookie} on localhost`).toBe("1");
  }
});

test("only page reads are redirected", () => {
  const answer = visit("https://portal.example/settings", undefined, { method: "POST" });
  expect(answer.headers.get("x-middleware-next")).toBe("1");
});
