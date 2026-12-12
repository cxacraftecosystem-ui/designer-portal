import { mkdirSync, readFileSync } from "node:fs";
import { join } from "node:path";

import { expect, test, type Browser, type Page } from "@playwright/test";
import * as ts from "typescript";

const OUT = process.env.DESIGN_OUT ?? join("test-results", "design-fidelity");
const BOARD = "TraceScale";
const HARNESS_PATH = "/__trace-scale-harness";

const ROOT = join(__dirname, "..");
const NODE_MODULES = join(ROOT, "node_modules");

const MODULES: readonly (readonly [string, string])[] = [
  ["@/lib/trace/engine/trueScale", join(ROOT, "lib", "trace", "engine", "trueScale.ts")],
  ["@/lib/photoScale", join(ROOT, "lib", "photoScale.ts")],
  ["@/components/ui/actionGroupLayout", join(ROOT, "components", "ui", "actionGroupLayout.ts")],
  ["@/components/ui/ActionGroup", join(ROOT, "components", "ui", "ActionGroup.tsx")],
  ["./geometryToSvg", join(ROOT, "components", "sketches", "upload", "geometryToSvg.ts")],
  ["./traceExport", join(ROOT, "components", "sketches", "upload", "traceExport.ts")],
  ["./TraceDownloadCard", join(ROOT, "components", "sketches", "upload", "TraceDownloadCard.tsx")]
];

const VENDOR: readonly (readonly [string, string])[] = [
  ["react", join(NODE_MODULES, "react", "cjs", "react.production.js")],
  ["react/jsx-runtime", join(NODE_MODULES, "react", "cjs", "react-jsx-runtime.production.js")],
  ["scheduler", join(NODE_MODULES, "scheduler", "cjs", "scheduler.production.js")],
  ["react-dom", join(NODE_MODULES, "react-dom", "cjs", "react-dom.production.js")],
  ["react-dom/client", join(NODE_MODULES, "react-dom", "cjs", "react-dom-client.production.js")],
  ["lucide-react", join(NODE_MODULES, "lucide-react", "dist", "cjs", "lucide-react.js")]
];

const LOADER = `
window.process = window.process || { env: { NODE_ENV: "production" } };
window.__mods = {};
window.__define = function (id, factory) { window.__mods[id] = { factory: factory, mod: null }; };
window.__require = function (id) {
  var entry = window.__mods[id];
  if (!entry) throw new Error("The harness has no module named " + id);
  if (entry.mod === null) {
    entry.mod = { exports: {} };
    entry.factory(entry.mod, entry.mod.exports, window.__require);
  }
  return entry.mod.exports;
};
`;

function compile(file: string): string {
  return ts.transpileModule(readFileSync(file, "utf8"), {
    fileName: file,
    compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX }
  }).outputText;
}

function define(id: string, code: string): string {
  return `window.__define(${JSON.stringify(id)}, function (module, exports, require) {\n${code}\n});`;
}

type State = "scaled" | "unscaled";
type Theme = "light" | "dark";

const MOUNT = (state: State) => `
(function () {
  var React = window.__require("react");
  var client = window.__require("react-dom/client");
  var card = window.__require("./TraceDownloadCard");
  var scale = window.__require("@/lib/photoScale");
  var scaled = ${JSON.stringify(state)} === "scaled";
  var mm = scaled ? scale.scaleFromReference(1000, 210) : null;
  var label = scale.exportSizeLabel(1000, 705, mm ? mm.mmPerPx : null);
  var props = {
    sizeLabel: label,
    scaled: scaled,
    disabled: false,
    running: null,
    edited: false,
    saved: null,
    onDownload: function () {},
    onSetScale: function () {}
  };
  client.createRoot(document.getElementById("root")).render(
    React.createElement("main", { className: "min-h-screen bg-bg-0 px-4 py-6" },
      React.createElement("div", { className: "mx-auto max-w-3xl" },
        React.createElement("section", { className: "rounded-md border border-line-200 bg-surface-50 p-3" },
          React.createElement("h4", { className: "text-sm font-medium text-ink-900" }, "Trace a sketch into line art"),
          React.createElement(card.TraceDownloadCard, props)
        )
      )
    )
  );
})();
`;

async function shell(browser: Browser): Promise<{ links: string[]; htmlClass: string; bodyClass: string }> {
  const context = await browser.newContext();
  const page = await context.newPage();
  await page.goto("/login");
  await page.waitForLoadState("networkidle");
  const found = await page.evaluate(() => ({
    links: Array.from(document.querySelectorAll<HTMLLinkElement>('link[rel="stylesheet"]')).map((link) => link.href),
    htmlClass: document.documentElement.className,
    bodyClass: document.body.className
  }));
  await context.close();
  return found;
}

async function harness(page: Page, found: { links: string[]; htmlClass: string; bodyClass: string }, theme: Theme, state: State) {
  const head = found.links.map((href) => `<link rel="stylesheet" href="${href}">`).join("");
  await page.route(`**${HARNESS_PATH}`, (route) =>
    route.fulfill({
      contentType: "text/html",
      body: `<!doctype html><html lang="en" data-theme="${theme}" class="${found.htmlClass}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">${head}</head><body class="${found.bodyClass}"><div id="root"></div></body></html>`
    })
  );
  await page.goto(HARNESS_PATH);
  await page.addScriptTag({ content: LOADER });
  for (const [id, file] of VENDOR) await page.addScriptTag({ content: define(id, readFileSync(file, "utf8")) });
  for (const [id, file] of MODULES) await page.addScriptTag({ content: define(id, compile(file)) });
  await page.addScriptTag({ content: MOUNT(state) });
  await expect(page.getByTestId("trace-download-card")).toBeVisible();
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
  await page.waitForTimeout(200);
}

function shotPath(variant: string): string {
  const dir = join(OUT, BOARD);
  mkdirSync(dir, { recursive: true });
  return join(dir, `impl-${variant}.png`);
}

test.describe.configure({ mode: "parallel" });

for (const width of [360, 768, 1280] as const) {
  for (const state of ["scaled", "unscaled"] as const) {
    for (const theme of width === 360 ? (["light", "dark"] as const) : (["light"] as const)) {
      test(`the export card at ${width}px, ${state}, ${theme}`, async ({ browser }) => {
        const found = await shell(browser);
        const context = await browser.newContext({
          viewport: { width, height: 900 },
          deviceScaleFactor: width <= 600 ? 2 : 1,
          isMobile: width < 900,
          hasTouch: width < 900,
          colorScheme: theme,
          reducedMotion: "reduce"
        });
        const page = await context.newPage();
        await harness(page, found, theme, state);
        const size = page.getByTestId("trace-export-size");
        await expect(size).toHaveText(state === "scaled" ? "210 × 148 mm" : "Not to scale");
        await expect(page.getByRole("button", { name: state === "scaled" ? "Change scale" : "Set scale" })).toBeVisible();
        const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
        expect(overflow).toBeLessThanOrEqual(0);
        await page.screenshot({ path: shotPath(`${state}-${width}${theme === "dark" ? "-dark" : ""}`), fullPage: true });
        await context.close();
      });
    }
  }
}
