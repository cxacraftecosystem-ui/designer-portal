import { mkdirSync } from "node:fs";
import { join } from "node:path";

import { expect, test, type Browser, type BrowserContext, type Page, type Route } from "@playwright/test";

import { DataExplorerFake } from "./support/dataExplorerFake";

const OUT = process.env.DESIGN_OUT ?? join("test-results", "design-fidelity");
const BOARD = "WebCleanPhoto";

type Theme = "light" | "dark";
type Size = { width: number; height: number };
type Json = Record<string, unknown>;

const DESKTOP: Size = { width: 1440, height: 900 };
const PHONE: Size = { width: 390, height: 844 };

const ORIGINAL: Json = {
  id: "orig-1",
  originalFilename: "Ajrakh-Block-Print_Bagru_2026-12-02_10-14.jpg",
  mediaType: "IMAGE",
  mimeType: "image/jpeg",
  sizeBytes: 812_000,
  objectKey: "media/orig-1.jpg",
  url: "/e2e-photos/original.jpg",
  caption: "Ajrakh block print, Bagru",
  linkedRecordType: "media",
  linkedRecordId: null,
  designWorkshopId: null,
  recordedAt: "2026-12-02T04:44:00Z",
  status: "APPROVED",
  createdAt: "2026-12-02T05:10:00Z",
  uploadedBy: { id: "u-lead", name: "Nandini Rao", email: "nandini@example.org", role: "ADMIN" },
  derivedFromId: null,
  derivation: null,
  derivedCopyIds: ["copy-1"]
};

const COPY: Json = {
  ...ORIGINAL,
  id: "copy-1",
  originalFilename: "Ajrakh-Block-Print_Cleaned-Photo_2026-12-02_10-14.jpg",
  objectKey: "media/copy-1.jpg",
  url: "/e2e-photos/cleaned.jpg",
  sizeBytes: 640_000,
  createdAt: "2026-12-12T06:20:00Z",
  derivedFromId: "orig-1",
  derivation: {
    method: "CLEAN_PHOTO",
    engineVersion: "1.1.0",
    params: { mode: "AUTO", strength: 1, deblock: true, evenLighting: false, appliedMode: "BILATERAL", effectiveSigma: 11.8 },
    sigmaYBefore: 11.8,
    sigmaYAfter: 3.1,
    flattened: false
  },
  derivedCopyIds: []
};

class CleanPhotoFake extends DataExplorerFake {
  readonly unanswered: string[] = [];

  override answer(method: string, path: string, query: URLSearchParams, body: Json | null) {
    if (method === "GET" && path === "/media/orig-1") return { status: 200, json: ORIGINAL };
    if (method === "GET" && path === "/media/copy-1") return { status: 200, json: COPY };
    if (method === "GET" && path === "/media") return { status: 200, json: { items: [COPY, ORIGINAL], total: 2, page: 1, pageSize: 20, pages: 1 } };
    const out = super.answer(method, path, query, body);
    if (!out) this.unanswered.push(`${method} ${path}`);
    return out;
  }
}

let photo: Buffer | null = null;

async function noisyPhoto(browser: Browser): Promise<Buffer> {
  if (photo) return photo;
  const context = await browser.newContext();
  const page = await context.newPage();
  const dataUrl = await page.evaluate(() => {
    const width = 1200;
    const height = 900;
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    const g = canvas.getContext("2d") as CanvasRenderingContext2D;
    g.fillStyle = "#a63a28";
    g.fillRect(0, 0, width, height);
    for (let y = 75; y < height + 75; y += 150) {
      for (let x = 75; x < width + 75; x += 150) {
        g.strokeStyle = "#16110f";
        g.lineWidth = 3;
        g.strokeRect(x - 70, y - 70, 140, 140);
        g.fillStyle = "#1d2742";
        g.beginPath();
        g.arc(x, y, 50, 0, Math.PI * 2);
        g.fill();
        g.fillStyle = "#ead9b2";
        for (let k = 0; k < 8; k += 1) {
          const a = (k * Math.PI) / 4;
          g.beginPath();
          g.ellipse(x + Math.cos(a) * 31, y + Math.sin(a) * 31, 15, 7, a, 0, Math.PI * 2);
          g.fill();
        }
        g.fillStyle = "#a63a28";
        g.beginPath();
        g.arc(x, y, 11, 0, Math.PI * 2);
        g.fill();
      }
    }
    const light = g.createRadialGradient(width * 0.3, height * 0.25, 40, width * 0.5, height * 0.5, width * 0.85);
    light.addColorStop(0, "rgba(255,255,255,0.12)");
    light.addColorStop(1, "rgba(0,0,0,0.38)");
    g.fillStyle = light;
    g.fillRect(0, 0, width, height);
    const image = g.getImageData(0, 0, width, height);
    const d = image.data;
    let seed = 7;
    const rand = () => (seed = (seed * 1103515245 + 12345) & 0x7fffffff) / 0x7fffffff;
    for (let i = 0; i < d.length; i += 4) {
      const n = Math.sqrt(-2 * Math.log(Math.max(1e-6, rand()))) * Math.cos(2 * Math.PI * rand()) * 18;
      d[i] += n + (rand() - 0.5) * 14;
      d[i + 1] += n;
      d[i + 2] += n + (rand() - 0.5) * 14;
    }
    g.putImageData(image, 0, 0);
    return canvas.toDataURL("image/jpeg", 0.72);
  });
  await context.close();
  photo = Buffer.from(dataUrl.split(",")[1], "base64");
  return photo;
}

async function open(browser: Browser, size: Size, theme: Theme): Promise<{ context: BrowserContext; page: Page; fake: CleanPhotoFake }> {
  const jpeg = await noisyPhoto(browser);
  const mobile = size.width < 900;
  const context = await browser.newContext({
    viewport: size,
    deviceScaleFactor: mobile ? 2 : 1,
    isMobile: mobile,
    hasTouch: mobile,
    colorScheme: theme,
    serviceWorkers: "block",
    reducedMotion: "reduce"
  });
  const fake = new CleanPhotoFake();
  await fake.install(context, theme);
  await context.route(
    (url) => url.pathname.startsWith("/e2e-photos/"),
    (route: Route) => route.fulfill({ status: 200, contentType: "image/jpeg", body: jpeg })
  );
  const page = await context.newPage();
  return { context, page, fake };
}

async function shoot(page: Page, variant: string) {
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
  await page.addStyleTag({ content: "*,*::before,*::after{transition:none!important;animation:none!important;caret-color:transparent!important}" });
  await page.waitForTimeout(400);
  const dir = join(OUT, BOARD);
  mkdirSync(dir, { recursive: true });
  await page.screenshot({ path: join(dir, `impl-${variant}.png`), fullPage: true });
}

for (const [label, size, theme] of [
  ["desktop", DESKTOP, "light"],
  ["phone", PHONE, "light"],
  ["desktop-dark", DESKTOP, "dark"]
] as const) {
  test(`impl CleanPhoto ${label}`, async ({ browser }) => {
    test.setTimeout(240_000);
    const { context, page, fake } = await open(browser, size, theme);
    try {
      await page.goto("/media/orig-1");
      const panel = page.getByTestId("clean-photo-panel");
      await expect(panel).toBeVisible({ timeout: 60_000 });
      await expect(panel.getByTestId("clean-photo-run")).toBeVisible();
      await shoot(page, `action-${label}`);

      await panel.getByTestId("clean-photo-run").click();
      await expect(panel.getByTestId("clean-photo-save")).toBeVisible({ timeout: 180_000 });
      await expect(panel.getByText(/^Noise /)).toBeVisible();
      await shoot(page, `wipe-${label}`);

      const lighting = panel.getByTestId("clean-photo-flatten");
      await expect(lighting).toBeVisible();
      await lighting.click();
      await expect(lighting).toHaveAttribute("aria-checked", "true");
      await panel.getByTestId("clean-photo-run").click();
      await expect(panel.getByTestId("clean-photo-save")).toBeVisible({ timeout: 180_000 });
      await expect(panel.getByText(/Lighting evened out/)).toBeVisible();
      await shoot(page, `lighting-${label}`);

      await page.goto("/media");
      await expect(page.getByText("Cleaned copy").locator("visible=true").first()).toBeVisible({ timeout: 60_000 });
      await shoot(page, `list-${label}`);
    } finally {
      console.log(`[clean-photo ${label}] unanswered: ${[...new Set(fake.unanswered)].join(", ")}`);
      await context.close();
    }
  });
}
