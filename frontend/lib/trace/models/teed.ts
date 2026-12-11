import { GrayF } from "@/lib/trace/engine/buffers";
import type { EdgeModel } from "@/lib/trace/engine/pipeline";
import { LEARNED } from "@/lib/trace/engine/spec.generated";
import { planTiles, visitTiles, type TensorRunner } from "@/lib/trace/models/tiles";

const SPEC = LEARNED.edge;

const MEANS = [SPEC.meanB, SPEC.meanG, SPEC.meanR] as const;

export function teedTileInput(src: GrayF, x0: number, y0: number, width: number, height: number): Float32Array {
  const plane = width * height;
  const out = new Float32Array(plane * 3);
  const w = src.width;
  const h = src.height;
  for (let ty = 0; ty < height; ty++) {
    const sy = Math.min(y0 + ty, h - 1);
    for (let tx = 0; tx < width; tx++) {
      const sx = Math.min(x0 + tx, w - 1);
      const g = src.data[sy * w + sx] * 255;
      const i = ty * width + tx;
      out[i] = g - MEANS[0];
      out[plane + i] = g - MEANS[1];
      out[2 * plane + i] = g - MEANS[2];
    }
  }
  return out;
}

export async function teedEdges(
  src: GrayF,
  run: TensorRunner,
  check: () => void = () => {},
  tile: number = SPEC.tile,
  overlap: number = SPEC.overlap,
): Promise<GrayF> {
  const plan = planTiles(src.width, src.height, tile, overlap, SPEC.multiple);
  const out = new GrayF(src.width, src.height);
  const data = out.data;
  const pw = plan.x.padded;
  const ph = plan.y.padded;
  for (const visit of visitTiles(plan)) {
    check();
    const input = teedTileInput(src, visit.x0, visit.y0, pw, ph);
    const prob = await run(input, 3, ph, pw);
    if (prob.length < pw * ph) throw new Error(`the edge model returned ${prob.length} values for a ${pw}x${ph} tile`);
    const wx = plan.x.weights[visit.column];
    const wy = plan.y.weights[visit.row];
    for (let ty = 0; ty < plan.y.size; ty++) {
      const rowWeight = wy[ty];
      const base = (visit.y0 + ty) * plan.width + visit.x0;
      for (let tx = 0; tx < plan.x.size; tx++) {
        data[base + tx] += prob[ty * pw + tx] * (wx[tx] * rowWeight);
      }
    }
  }
  check();
  return out;
}

export function teedEdgeModel(run: TensorRunner, check: () => void = () => {}): EdgeModel {
  return {
    id: SPEC.modelId,
    displayName: SPEC.label,
    isAvailable: true,
    infer: (src: GrayF) => teedEdges(src, run, check),
  };
}
