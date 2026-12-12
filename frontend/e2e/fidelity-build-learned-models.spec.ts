import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync } from "node:fs";
import { join } from "node:path";

import { chromium, expect, test, type Browser } from "@playwright/test";
import { createElement, Fragment, type ReactNode } from "react";
import { renderToStaticMarkup } from "react-dom/server";

import { LearnedCleanProgressBar } from "@/components/media/LearnedDenoiseOption";
import { LearnedModelDownload } from "@/components/sketches/upload/LearnedModelDownload";
import { learnedLabel, learnedOffer, type LearnedOffer } from "@/components/sketches/upload/learnedModels";
import { ControlGroups } from "@/components/sketches/upload/SketchTraceField";
import type { LearnedModelState } from "@/components/sketches/upload/useLearnedModel";
import { Toggle } from "@/components/ui/Toggle";
import { defaultTraceParams } from "@/lib/trace/engine/params";
import { LEARNED } from "@/lib/trace/engine/spec.generated";
import { IMAGE_MODELS, ORT_RUNTIME_BINARIES, type ArtifactFile } from "@/lib/trace/models/catalogue";
import { parseModelListing } from "@/lib/trace/models/manifest";

const FRONTEND = join(__dirname, "..");
const OUT = join(process.env.DESIGN_OUT ?? join("test-results", "design-fidelity"), "LearnedModels");
const WIDTHS = [360, 768, 1280] as const;

function row(files: readonly ArtifactFile[]) {
  return {
    artifactId: files[0].artifactId,
    kind: "image",
    files: files.map((file) => ({ fileName: file.fileName, url: `/api/model-artifacts/${file.artifactId}/files/${file.fileName}`, bytes: file.bytes, sha256: file.sha256 }))
  };
}

const LISTING = parseModelListing({
  artifacts: [row(IMAGE_MODELS.filter((m) => m.role === "edge")), row(IMAGE_MODELS.filter((m) => m.role === "denoise")), row([ORT_RUNTIME_BINARIES.wasm, ORT_RUNTIME_BINARIES.webgpu])]
});
const PROBE = { wasm: true, webGpu: true, deviceMemoryGb: 8, crossOriginIsolated: false, hardwareConcurrency: 8 };
const EDGE = learnedOffer("edge", LISTING, PROBE)!;
const DENOISE = learnedOffer("denoise", LISTING, PROBE)!;

function state(offer: LearnedOffer | null, ready: boolean, fraction: number | null, failed = false): LearnedModelState {
  return {
    offer,
    ready,
    progress: offer !== null && fraction !== null ? { received: Math.round(offer.bytes * fraction), total: offer.bytes } : null,
    failed,
    download: () => undefined,
    cancel: () => undefined
  };
}

const html = (node: ReactNode) => renderToStaticMarkup(createElement(Fragment, null, node));

function caption(text: string): ReactNode {
  return createElement("p", { className: "field-label mb-2", "data-harness": "" }, text);
}

function edges(label: string, learned: LearnedModelState, chosen: boolean): ReactNode {
  const params = defaultTraceParams();
  const shown = chosen ? { ...params, edge: { ...params.edge, engine: LEARNED.edge.option, modelId: LEARNED.edge.modelId } } : params;
  return createElement(
    "section",
    { className: "grid gap-1", "data-state": label },
    caption(label),
    createElement(ControlGroups, {
      params: shown as typeof params,
      advanced: true,
      modifiedSet: new Set<string>(),
      onPatch: () => undefined,
      idPrefix: `trace-${label.toLowerCase()}`,
      learnedEdges: learned
    })
  );
}

function cleanPhoto(label: string, body: ReactNode): ReactNode {
  return createElement(
    "section",
    { className: "grid gap-1", "data-state": label },
    caption(label),
    createElement("div", { className: "panel grid gap-3 p-4" }, body)
  );
}

const SETTINGS = html([
  edges("Offered", state(EDGE, false, null), false),
  edges("Downloading", state(EDGE, false, 0.42), false),
  edges("Stopped", state(EDGE, false, null, true), false),
  edges("Downloaded", state(EDGE, true, null), true)
]);

function denoiseToggle(checked: boolean): ReactNode {
  return createElement(Toggle, { label: learnedLabel("denoise"), description: "About 12 s on this device", checked, onChange: () => undefined });
}

const CLEAN = html([
  cleanPhoto("Offered", createElement(LearnedModelDownload, { state: state(DENOISE, false, null) })),
  cleanPhoto("Downloading", createElement(LearnedModelDownload, { state: state(DENOISE, false, 0.63) })),
  cleanPhoto("Within budget", denoiseToggle(false)),
  cleanPhoto(
    "Cleaning",
    createElement(Fragment, null, denoiseToggle(true), createElement(LearnedCleanProgressBar, { progress: { done: 7, total: 12 } }))
  )
]);

function fontFace(family: string, file: string): string {
  const data = readFileSync(join(FRONTEND, "fonts", file)).toString("base64");
  return `@font-face{font-family:"${family}";src:url(data:font/woff2;base64,${data}) format("woff2");font-weight:100 900;font-display:block}`;
}

const COMPILE_CSS =
  'const fs=require("fs");const postcss=require("postcss");const tailwind=require("@tailwindcss/postcss");' +
  'const from=process.argv[1];postcss([tailwind()]).process(fs.readFileSync(from,"utf8"),{from}).then((r)=>process.stdout.write(r.css),(e)=>{console.error(e);process.exit(1);});';

let css = "";
let browser: Browser | null = null;

async function launch(): Promise<Browser | null> {
  for (const options of [{}, { channel: "chrome" }, { channel: "msedge" }]) {
    try {
      return await chromium.launch(options);
    } catch {
      continue;
    }
  }
  return null;
}

test.describe.configure({ mode: "serial" });

test.afterAll(async () => {
  await browser?.close();
});

test.beforeAll(async () => {
  browser = await launch();
  const from = join(FRONTEND, "app", "globals.css");
  const env = { ...process.env };
  delete env.NODE_OPTIONS;
  const compiled = execFileSync(process.execPath, ["-e", COMPILE_CSS, from], { cwd: FRONTEND, env, encoding: "utf8", maxBuffer: 64 * 1024 * 1024 });
  css =
    fontFace("Inter Var", "inter-latin-var.woff2") +
    fontFace("Jakarta Var", "jakarta-latin-var.woff2") +
    ':root{--font-inter:"Inter Var";--font-jakarta:"Jakarta Var"}' +
    compiled;
});

async function shoot(scene: string, body: string, width: number, theme: "light" | "dark") {
  test.skip(browser === null, "No Chromium, Chrome or Edge on this machine to draw in.");
  const context = await browser!.newContext({ viewport: { width, height: 900 }, deviceScaleFactor: width <= 600 ? 2 : 1, isMobile: width < 900, hasTouch: width < 900, colorScheme: theme });
  const page = await context.newPage();
  await page.setContent(
    `<!doctype html><html lang="en" data-theme="${theme}" data-reduced-motion="true"><head><meta name="viewport" content="width=device-width, initial-scale=1"><style>${css}</style></head>` +
      `<body class="bg-bg-0 font-sans text-ink-900 antialiased"><main class="mx-auto grid max-w-2xl gap-6 px-4 py-6">${body}</main></body></html>`
  );
  await page.evaluate(() => {
    for (const set of Array.from(document.querySelectorAll("section[data-state]"))) {
      for (const group of Array.from(set.querySelectorAll("fieldset"))) {
        if (group.querySelector("legend")?.textContent !== "Edges") group.remove();
      }
      for (const rows of Array.from(set.querySelectorAll("fieldset > .grid"))) {
        for (const extra of Array.from(rows.children).slice(2)) extra.remove();
      }
    }
  });
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
  const wide = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(wide, `${scene} at ${width}px scrolls sideways`).toBeLessThanOrEqual(0);
  mkdirSync(OUT, { recursive: true });
  await page.screenshot({ path: join(OUT, `${scene}-${width}${theme === "dark" ? "-dark" : ""}.png`), fullPage: true });
  await context.close();
}

for (const width of WIDTHS) {
  test(`impl LearnedModels trace settings at ${width}`, async () => {
    expect(SETTINGS).toContain("Learned (motifs; weaker on texture)");
    expect(SETTINGS).toContain("14.4 MB download");
    await shoot("trace-settings", SETTINGS, width, "light");
    if (width !== 768) await shoot("trace-settings", SETTINGS, width, "dark");
  });
  test(`impl LearnedModels clean photo at ${width}`, async () => {
    expect(CLEAN).toContain("Learned denoise (camera noise)");
    expect(CLEAN).toContain("83.5 MB download");
    await shoot("clean-photo", CLEAN, width, "light");
    if (width !== 768) await shoot("clean-photo", CLEAN, width, "dark");
  });
}
