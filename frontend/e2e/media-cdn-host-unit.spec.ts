import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";

import { expect, test } from "@playwright/test";

import {
  isPresignedUrl,
  presignedExpiryAt,
  presignedUrlExpired,
  presignedUrlExpiresSoon
} from "@/lib/mediaUrlRefresh";

const FRONTEND = join(__dirname, "..");
const NEXT_CONFIG = readFileSync(join(FRONTEND, "next.config.ts"), "utf8");
const NOON = Date.UTC(2026, 8, 3, 10, 0, 0);
const CDN_HOST = "d111111abcdef8.cloudfront.net";

function cdnSigned(expiresAtSeconds: number): string {
  return (
    `https://${CDN_HOST}/media/u1/pit-loom.jpg` +
    "?response-content-disposition=inline%3B%20filename%3D%22pit-loom.jpg%22" +
    "&response-content-type=image%2Fjpeg" +
    `&Expires=${expiresAtSeconds}` +
    "&Signature=Q2xvdWRGcm9udA__~abc-def" +
    "&Key-Pair-Id=K2JCJMDEHXQW5F"
  );
}

test("a CloudFront signed url reads as signed and dies at its Expires", () => {
  const url = cdnSigned(NOON / 1000);
  expect(isPresignedUrl(url)).toBe(true);
  expect(presignedExpiryAt(url)).toBe(NOON);
  expect(presignedUrlExpired(url, NOON - 11_000)).toBe(false);
  expect(presignedUrlExpired(url, NOON - 10_000)).toBe(true);
  expect(presignedUrlExpiresSoon(url, NOON - 60_000)).toBe(true);
});

test("a CloudFront url without its key pair id is not guessed at", () => {
  const url = `https://${CDN_HOST}/media/u1/pit-loom.jpg?Expires=1788429600&Signature=abc`;
  expect(isPresignedUrl(url)).toBe(false);
  expect(presignedExpiryAt(url)).toBeNull();
  expect(presignedUrlExpired(url, NOON)).toBe(false);
});

test("next/image accepts the CloudFront media host", () => {
  expect(NEXT_CONFIG).toContain('hostname: "**.cloudfront.net"');
});

test("no content security policy shuts out the CloudFront media host", () => {
  const policies = [...NEXT_CONFIG.matchAll(/"Content-Security-Policy",\s*value:\s*"([^"]*)"/g)].map(
    (match) => match[1]
  );
  expect(policies.length).toBeGreaterThan(0);
  for (const policy of policies) {
    for (const directive of policy.split(";").map((part) => part.trim())) {
      const [name, ...sources] = directive.split(/\s+/);
      if (!["default-src", "img-src", "media-src", "connect-src"].includes(name)) continue;
      expect(
        sources.some((source) => ["*", "https:", "https://*.cloudfront.net"].includes(source)),
        `${name} must admit the media CDN`
      ).toBe(true);
    }
  }
});

test("service workers leave cross-origin media to the network", () => {
  for (const name of ["sw.js", "download-stream-sw.js"]) {
    const path = join(FRONTEND, "public", name);
    if (!existsSync(path)) continue;
    expect(readFileSync(path, "utf8"), name).toContain(
      "url.origin !== globalThis.location.origin"
    );
  }
});
