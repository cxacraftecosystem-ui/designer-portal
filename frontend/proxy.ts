import { NextResponse, type NextRequest } from "next/server";

import {
  apiOrigin,
  csrfRefusal,
  refuseCrossSite,
  refuseUnconfigured,
  readCookie,
  sessionTokenOf,
  upstreamHeaders,
  upstreamUrl
} from "@/lib/server/apiProxy";
import {
  INSECURE_SESSION_COOKIE,
  INSECURE_SESSION_MARKER_COOKIE,
  SESSION_COOKIE,
  SESSION_MARKER_COOKIE
} from "@/lib/sessionCookie";
import { signInHref } from "@/lib/sessionReturn";

const SESSION_ROUTES = new Set([
  "/api/auth/login",
  "/api/auth/two-factor/verify",
  "/api/auth/change-password",
  "/api/auth/logout",
  "/api/session/adopt",
  "/api/session/end"
]);

const ROUTER_PARAMS = ["_rsc"];

const SESSION_COOKIE_NAMES = [SESSION_COOKIE, SESSION_MARKER_COOKIE, INSECURE_SESSION_COOKIE, INSECURE_SESSION_MARKER_COOKIE];

function mayHoldSession(request: NextRequest): boolean {
  return SESSION_COOKIE_NAMES.some((name) => readCookie(request.headers, name) !== null);
}

function returnPath(request: NextRequest): string {
  const params = new URLSearchParams(request.nextUrl.search);
  ROUTER_PARAMS.forEach((name) => params.delete(name));
  const search = params.toString();
  return search ? `${request.nextUrl.pathname}?${search}` : request.nextUrl.pathname;
}

export function signInRedirect(request: NextRequest): NextResponse {
  if (request.method !== "GET" && request.method !== "HEAD") return NextResponse.next();
  if (mayHoldSession(request)) return NextResponse.next();
  return NextResponse.redirect(new URL(signInHref(returnPath(request)), request.url), 307);
}

export function proxy(request: NextRequest) {
  const path = request.nextUrl.pathname;
  if (path !== "/api" && !path.startsWith("/api/")) return signInRedirect(request);
  if (SESSION_ROUTES.has(path)) return NextResponse.next();
  if (csrfRefusal(request)) return refuseCrossSite();
  const origin = apiOrigin();
  if (!origin) return refuseUnconfigured();
  const headers = upstreamHeaders(request, sessionTokenOf(request));
  const response = NextResponse.rewrite(new URL(upstreamUrl(request, origin)), { request: { headers } });
  response.headers.set("x-vercel-enable-rewrite-caching", "0");
  return response;
}

export const config = {
  matcher: [
    "/api/:path*",
    "/activity/:path*",
    "/admin/:path*",
    "/annual-plan/:path*",
    "/artisans/:path*",
    "/crafts/:path*",
    "/dashboard/:path*",
    "/data/:path*",
    "/design-review/:path*",
    "/design-workshop-approvals/:path*",
    "/design-workshop-inspections/:path*",
    "/design-workshops/:path*",
    "/designers/:path*",
    "/digest/:path*",
    "/e2e-shell-fault/:path*",
    "/feedback/:path*",
    "/guide/:path*",
    "/map/:path*",
    "/media/:path*",
    "/ministry-dashboard/:path*",
    "/ministry-exports/:path*",
    "/notifications/:path*",
    "/officers/:path*",
    "/processes/:path*",
    "/products/:path*",
    "/questionnaire/:path*",
    "/questionnaires/:path*",
    "/remote/:path*",
    "/review/:path*",
    "/sanction-orders/:path*",
    "/scan/:path*",
    "/search/:path*",
    "/settings/:path*",
    "/sharing/:path*",
    "/sketches-and-prototypes/:path*",
    "/tasks/:path*",
    "/tools/:path*",
    "/users/:path*",
    "/workshop-access/:path*",
    "/workshops/:path*"
  ]
};
