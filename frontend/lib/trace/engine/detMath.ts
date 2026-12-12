export function pow(x: number, y: number): number {
  if (y === 0) return 1;
  if (x === 1) return 1;
  if (Number.isNaN(x) || Number.isNaN(y)) return NaN;
  if (x === 0) return y > 0 ? 0 : Infinity;
  if (x < 0) return NaN;
  return Math.exp(y * Math.log(x));
}

export function cbrt(x: number): number {
  if (x === 0 || !Number.isFinite(x)) return x;
  const a = x < 0 ? -x : x;
  let r = Math.exp(Math.log(a) / 3);
  r -= (r * r * r - a) / (3 * r * r);
  return x < 0 ? -r : r;
}

export function hypot(x: number, y: number): number {
  return Math.sqrt(x * x + y * y);
}
