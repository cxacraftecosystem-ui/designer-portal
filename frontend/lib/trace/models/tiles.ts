export type TileAxis = {
  readonly origins: readonly number[];
  readonly size: number;
  readonly padded: number;
  readonly weights: readonly Float64Array[];
};

export type TilePlan = {
  readonly width: number;
  readonly height: number;
  readonly x: TileAxis;
  readonly y: TileAxis;
  readonly count: number;
};

export type TensorRunner = (input: Float32Array, channels: number, height: number, width: number) => Promise<Float32Array>;

function roundUp(value: number, multiple: number): number {
  return Math.ceil(value / multiple) * multiple;
}

function origins(length: number, tile: number, overlap: number): number[] {
  if (length <= tile) return [0];
  const stride = tile - overlap;
  const out: number[] = [];
  for (let o = 0; ; o += stride) {
    if (o + tile >= length) {
      out.push(length - tile);
      return out;
    }
    out.push(o);
  }
}

function axis(length: number, tile: number, overlap: number, multiple: number): TileAxis {
  const starts = origins(length, tile, overlap);
  const size = Math.min(length, tile);
  const padded = length <= tile ? roundUp(length, multiple) : tile;
  const raw: Float64Array[] = starts.map((_, i) => {
    const w = new Float64Array(size);
    for (let t = 0; t < size; t++) {
      let v = 1;
      if (i > 0) v = Math.min(v, (t + 0.5) / overlap);
      if (i < starts.length - 1) v = Math.min(v, (size - t - 0.5) / overlap);
      w[t] = v;
    }
    return w;
  });
  const total = new Float64Array(length);
  starts.forEach((o, i) => {
    for (let t = 0; t < size; t++) total[o + t] += raw[i][t];
  });
  const weights = starts.map((o, i) => {
    const w = new Float64Array(size);
    for (let t = 0; t < size; t++) w[t] = raw[i][t] / total[o + t];
    return w;
  });
  return { origins: starts, size, padded, weights };
}

export function planTiles(width: number, height: number, tile: number, overlap: number, multiple: number): TilePlan {
  if (!(width > 0 && height > 0)) throw new Error("A tiled run needs an image with pixels");
  if (tile % multiple !== 0 || overlap * 2 >= tile) throw new Error("The tile size does not fit the model");
  const x = axis(width, tile, overlap, multiple);
  const y = axis(height, tile, overlap, multiple);
  return { width, height, x, y, count: x.origins.length * y.origins.length };
}

export type TileVisit = {
  readonly index: number;
  readonly row: number;
  readonly column: number;
  readonly x0: number;
  readonly y0: number;
};

export function* visitTiles(plan: TilePlan): Generator<TileVisit> {
  let index = 0;
  for (let row = 0; row < plan.y.origins.length; row++) {
    for (let column = 0; column < plan.x.origins.length; column++) {
      yield { index: index++, row, column, x0: plan.x.origins[column], y0: plan.y.origins[row] };
    }
  }
}

export function sourceIndex(plan: TilePlan, visit: TileVisit, tx: number, ty: number): number {
  const sx = Math.min(visit.x0 + tx, plan.width - 1);
  const sy = Math.min(visit.y0 + ty, plan.height - 1);
  return sy * plan.width + sx;
}
