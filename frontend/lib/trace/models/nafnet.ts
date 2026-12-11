import { RgbaImage } from "@/lib/trace/engine/buffers";
import { LEARNED } from "@/lib/trace/engine/spec.generated";
import { planTiles, visitTiles, type TensorRunner, type TilePlan } from "@/lib/trace/models/tiles";

const SPEC = LEARNED.denoise;

export class LearnedBudgetError extends Error {
  constructor(
    readonly estimateMs: number,
    readonly budgetMs: number,
  ) {
    super(`The learned denoiser would take about ${Math.ceil(estimateMs / 1000)} s here, over its ${budgetMs / 1000} s budget`);
    this.name = "LearnedBudgetError";
  }
}

export type DenoiseOptions = {
  readonly check?: () => void;
  readonly onTile?: (done: number, total: number) => void;
  readonly budgetMs?: number;
  readonly now?: () => number;
  readonly tile?: number;
  readonly overlap?: number;
};

export type DenoiseRun = {
  readonly image: RgbaImage;
  readonly tiles: number;
  readonly firstTileMs: number;
  readonly estimateMs: number;
  readonly millis: number;
};

export type DenoiseProbe = {
  readonly tiles: number;
  readonly firstTileMs: number;
  readonly estimateMs: number;
  readonly budgetMs: number;
  readonly withinBudget: boolean;
};

export function denoisePlan(width: number, height: number, tile: number = SPEC.tile, overlap: number = SPEC.overlap): TilePlan {
  return planTiles(width, height, tile, overlap, SPEC.multiple);
}

export function nafnetTileInput(image: RgbaImage, x0: number, y0: number, width: number, height: number): Float32Array {
  const plane = width * height;
  const out = new Float32Array(plane * 3);
  const w = image.width;
  const h = image.height;
  const px = image.pixels;
  for (let ty = 0; ty < height; ty++) {
    const sy = Math.min(y0 + ty, h - 1);
    for (let tx = 0; tx < width; tx++) {
      const v = px[sy * w + Math.min(x0 + tx, w - 1)];
      const i = ty * width + tx;
      out[i] = ((v >>> 16) & 0xff) / 255;
      out[plane + i] = ((v >>> 8) & 0xff) / 255;
      out[2 * plane + i] = (v & 0xff) / 255;
    }
  }
  return out;
}

function byte(v: number): number {
  return Math.round((v < 0 ? 0 : v > 1 ? 1 : v) * 255);
}

function flush(band: Float32Array, bandRows: number, src: RgbaImage, out: Uint32Array, top: number, rows: number): void {
  const w = src.width;
  const plane = w * bandRows;
  const px = src.pixels;
  for (let y = 0; y < rows; y++) {
    for (let x = 0; x < w; x++) {
      const i = y * w + x;
      const o = (top + y) * w + x;
      out[o] = ((px[o] & 0xff000000) | (byte(band[i]) << 16) | (byte(band[plane + i]) << 8) | byte(band[2 * plane + i])) >>> 0;
    }
  }
}

function shift(band: Float32Array, width: number, rows: number, by: number): void {
  const plane = width * rows;
  for (let c = 0; c < 3; c++) {
    const base = c * plane;
    band.copyWithin(base, base + by * width, base + plane);
    band.fill(0, base + plane - by * width, base + plane);
  }
}

export async function nafnetDenoise(image: RgbaImage, run: TensorRunner, options: DenoiseOptions = {}): Promise<DenoiseRun> {
  const check = options.check ?? (() => {});
  const now = options.now ?? (() => performance.now());
  const plan = denoisePlan(image.width, image.height, options.tile, options.overlap);
  const w = plan.width;
  const rows = plan.y.size;
  const pw = plan.x.padded;
  const ph = plan.y.padded;
  const band = new Float32Array(3 * w * rows);
  const plane = w * rows;
  const out = new Uint32Array(w * plan.height);
  const started = now();
  let firstTileMs = 0;
  let estimateMs = 0;
  let top = plan.y.origins[0];
  for (const visit of visitTiles(plan)) {
    check();
    if (visit.y0 !== top) {
      flush(band, rows, image, out, top, visit.y0 - top);
      shift(band, w, rows, visit.y0 - top);
      top = visit.y0;
    }
    const tileStarted = now();
    const rgb = await run(nafnetTileInput(image, visit.x0, visit.y0, pw, ph), 3, ph, pw);
    if (rgb.length < 3 * pw * ph) throw new Error(`the denoiser returned ${rgb.length} values for a ${pw}x${ph} tile`);
    if (visit.index === 0) {
      firstTileMs = now() - tileStarted;
      estimateMs = firstTileMs * plan.count;
      if (options.budgetMs !== undefined && estimateMs > options.budgetMs) throw new LearnedBudgetError(estimateMs, options.budgetMs);
    }
    const wx = plan.x.weights[visit.column];
    const wy = plan.y.weights[visit.row];
    const tilePlane = pw * ph;
    for (let c = 0; c < 3; c++) {
      for (let ty = 0; ty < rows; ty++) {
        const rowWeight = wy[ty];
        const base = c * plane + (visit.y0 - top + ty) * w + visit.x0;
        const from = c * tilePlane + ty * pw;
        for (let tx = 0; tx < plan.x.size; tx++) {
          band[base + tx] += rgb[from + tx] * (wx[tx] * rowWeight);
        }
      }
    }
    options.onTile?.(visit.index + 1, plan.count);
  }
  check();
  flush(band, rows, image, out, top, rows);
  return { image: new RgbaImage(w, plan.height, out), tiles: plan.count, firstTileMs, estimateMs, millis: now() - started };
}

export async function probeDenoise(
  width: number,
  height: number,
  run: TensorRunner,
  budgetMs: number,
  now: () => number = () => performance.now(),
): Promise<DenoiseProbe> {
  const plan = denoisePlan(width, height);
  const pw = plan.x.padded;
  const ph = plan.y.padded;
  const input = new Float32Array(3 * pw * ph);
  for (let i = 0; i < input.length; i++) input[i] = ((i * 2654435761) >>> 24) / 255;
  const started = now();
  await run(input, 3, ph, pw);
  const firstTileMs = now() - started;
  const estimateMs = firstTileMs * plan.count;
  return { tiles: plan.count, firstTileMs, estimateMs, budgetMs, withinBudget: estimateMs <= budgetMs };
}
