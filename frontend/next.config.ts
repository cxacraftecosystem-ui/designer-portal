import { copyFileSync, existsSync, mkdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import type { NextConfig } from "next";
import { PHASE_DEVELOPMENT_SERVER, PHASE_PRODUCTION_BUILD } from "next/constants";

const ORT_RUNTIME_FILES = [
  "ort.wasm.min.mjs",
  "ort.webgpu.min.mjs",
  "ort-wasm-simd-threaded.mjs",
  "ort-wasm-simd-threaded.wasm",
  "ort-wasm-simd-threaded.asyncify.mjs",
  "ort-wasm-simd-threaded.asyncify.wasm"
];

function copyOrtRuntime(): void {
  const packageDir = join(__dirname, "node_modules", "onnxruntime-web");
  const pinned = JSON.parse(readFileSync(join(__dirname, "package.json"), "utf8")).dependencies["onnxruntime-web"];
  const installed = JSON.parse(readFileSync(join(packageDir, "package.json"), "utf8")).version;
  if (installed !== pinned) throw new Error(`onnxruntime-web ${installed} is installed, package.json pins ${pinned}`);
  const target = join(__dirname, "public", "ort", installed);
  mkdirSync(target, { recursive: true });
  for (const name of ORT_RUNTIME_FILES) {
    const from = join(packageDir, "dist", name);
    const to = join(target, name);
    if (existsSync(to) && statSync(to).size === statSync(from).size) continue;
    copyFileSync(from, to);
  }
}

const isProduction = process.env.NODE_ENV === "production";

const remotePatterns: NonNullable<NextConfig["images"]>["remotePatterns"] = [
  { protocol: "https", hostname: "**.cloudfront.net", pathname: "/**" },
  {
    protocol: "https",
    hostname: "designrepo-media-626159998512.s3.dualstack.ap-south-1.amazonaws.com",
    pathname: "/**"
  },
  {
    protocol: "https",
    hostname: "designrepo-media-626159998512.s3.ap-south-1.amazonaws.com",
    pathname: "/**"
  },
  { protocol: "http", hostname: "localhost", port: "9000", pathname: "/**" },
  { protocol: "http", hostname: "127.0.0.1", port: "9000", pathname: "/**" }
];

const securityHeaders = [
  { key: "X-Content-Type-Options", value: "nosniff" },
  { key: "X-Frame-Options", value: "DENY" },
  { key: "Content-Security-Policy", value: "frame-ancestors 'none'" },
  { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
  {
    key: "Permissions-Policy",
    value: [
      "geolocation=(self)",
      "microphone=(self)",
      "camera=(self)",
      "clipboard-write=(self)",
      "autoplay=(self)",
      "accelerometer=()",
      "gyroscope=()",
      "magnetometer=()",
      "payment=()",
      "usb=()",
      "xr-spatial-tracking=()"
    ].join(", ")
  }
];

const nextConfig: NextConfig = {
  reactStrictMode: true,
  env: {
    NEXT_PUBLIC_BUILD_NUMBER: process.env.NEXT_PUBLIC_BUILD_NUMBER || process.env.GITHUB_RUN_NUMBER || ""
  },
  experimental: {
    proxyClientMaxBodySize: "64mb",
    proxyTimeout: 300_000
  },
  turbopack: {
    root: __dirname
  },
  images: {
    remotePatterns
  },
  async redirects() {
    return [{ source: "/settings/workshop-access", destination: "/workshop-access", permanent: false }];
  },
  async headers() {
    return [
      {
        source: "/sw.js",
        headers: [{ key: "Cache-Control", value: "no-cache, no-store, must-revalidate" }]
      },
      {
        source: "/.well-known/assetlinks.json",
        headers: [{ key: "Content-Type", value: "application/json" }]
      },
      {
        source: "/ort/:path*",
        headers: [{ key: "Cache-Control", value: "public, max-age=31536000, immutable" }]
      },
      {
        source: "/:path*",
        headers: [
          ...securityHeaders,
          ...(isProduction
            ? [
                {
                  key: "Strict-Transport-Security",
                  value: "max-age=63072000; includeSubDomains; preload"
                }
              ]
            : [])
        ]
      }
    ];
  }
};

export default function config(phase: string): NextConfig {
  if (phase === PHASE_PRODUCTION_BUILD || phase === PHASE_DEVELOPMENT_SERVER) copyOrtRuntime();
  return nextConfig;
}
