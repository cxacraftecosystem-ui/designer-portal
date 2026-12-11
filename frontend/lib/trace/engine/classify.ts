import { GrayF, RgbaImage } from './buffers';
import * as Chroma from './chroma';
import { toGray } from './color';
import { rectSum, summedAreaTable } from './convolve';
import * as Distance from './distance';
import { detectAuto } from './edgeCanny';
import * as Flatten from './flatten';
import * as Noise from './noise';
import { scaleToLongEdge } from './resample';
import { CLASSIFIER, DenoiseMode } from './spec.generated';
import { fixed, otsu, otsuSeparability } from './threshold';

export enum SourceKind {
  UNKNOWN = 'UNKNOWN',
  LINE_ART = 'LINE_ART',
  FLAT_GRAPHIC = 'FLAT_GRAPHIC',
  TEXTURED = 'TEXTURED',
  SMOOTH_OBJECT = 'SMOOTH_OBJECT',
  PHOTOGRAPH = 'PHOTOGRAPH',
}

export interface ClassScores {
  readonly lineArt: number;
  readonly flatGraphic: number;
  readonly textured: number;
  readonly smoothObject: number;
  readonly photograph: number;
}

export interface SourceProfile {
  readonly bimodality: number;
  readonly edgeDensity: number;
  readonly orientationEntropy: number;
  readonly saturationSpread: number;
  readonly isLineArt: boolean;
  readonly isHighTexture: boolean;
  readonly isFlatGraphic: boolean;
  readonly suggestion: string;
  readonly backgroundUniformity?: number;
  readonly subjectCoverage?: number;
  readonly strokeWidthPx?: number;
  readonly strokeWidthConsistency?: number;
  readonly colourCount?: number;
  readonly paletteFlatness?: number;
  readonly orientationConcentration?: number;
  readonly dominantOrientation?: number;
  readonly textureEnergy?: number;
  readonly separableSubject?: boolean;
  readonly scores?: ClassScores;
  readonly kind?: SourceKind;
  readonly confidence?: number;
}

export interface FigureGround {
  readonly backgroundUniformity: number;
  readonly coverage: number;
}

export const PROXY_LONG_EDGE = CLASSIFIER.proxyLongEdge;

const SUGGESTED_STYLES: Readonly<Record<string, string>> = CLASSIFIER.styles;

const NO_SCORES: ClassScores = {
  lineArt: 0,
  flatGraphic: 0,
  textured: 0,
  smoothObject: 0,
  photograph: 0,
};

function clamp01(v: number): number {
  if (!Number.isFinite(v)) return 0;
  return v < 0 ? 0 : v > 1 ? 1 : v;
}

function ramp(v: number, lo: number, hi: number): number {
  if (hi <= lo) return v >= hi ? 1 : 0;
  return clamp01((v - lo) / (hi - lo));
}

export function suggestedStyle(kind: SourceKind): string {
  return SUGGESTED_STYLES[kind] ?? SUGGESTED_STYLES[SourceKind.UNKNOWN];
}

interface Content {
  readonly rgb: RgbaImage;
  readonly gray: GrayF;
}

function channel(v: number, delta: number): number {
  const o = Math.floor(v + delta + 0.5);
  return o < 0 ? 0 : o > 255 ? 255 : o;
}

function contentOf(proxy: RgbaImage): Content {
  const measured = Noise.estimate(proxy);
  const rgb = Chroma.applies(measured.sigmaCb, measured.sigmaCr)
    ? Chroma.denoise(proxy, Chroma.radius(measured.sigmaCb, measured.sigmaCr))
    : proxy;
  const before = toGray(rgb);
  const denoised = Noise.apply(before, Noise.plan(DenoiseMode.AUTO, 1, measured.sigmaY, 0));
  const lighting = Flatten.measureGray(denoised);
  const even = Flatten.uneven(lighting) ? Flatten.applyGray(denoised, lighting) : denoised;
  let out = rgb;
  if (even !== before) {
    const px = rgb.pixels;
    const moved = new Uint32Array(px.length);
    const a = before.data;
    const b = even.data;
    for (let i = 0; i < px.length; i++) {
      const v = px[i];
      const delta = (b[i] - a[i]) * 255;
      moved[i] =
        ((v & 0xff000000) |
          (channel((v >>> 16) & 0xff, delta) << 16) |
          (channel((v >>> 8) & 0xff, delta) << 8) |
          channel(v & 0xff, delta)) >>>
        0;
    }
    out = new RgbaImage(rgb.width, rgb.height, moved);
  }
  if (!lighting.lightOnDark) return { rgb: out, gray: even };
  const inverted = new Float32Array(even.data.length);
  for (let i = 0; i < inverted.length; i++) inverted[i] = 1 - even.data[i];
  return { rgb: out, gray: new GrayF(even.width, even.height, inverted) };
}

export function profile(src: RgbaImage): SourceProfile {
  const content = contentOf(scaleToLongEdge(src, CLASSIFIER.proxyLongEdge));
  const proxy = content.rgb;
  const gray = content.gray;

  const bimodality = clamp01(otsuSeparability(gray));
  const t = otsu(gray);
  const modes = classMeans(gray, t);
  const edges = detectAuto(gray, CLASSIFIER.edgeSigma);
  const edgeDensity = edges.countTrue() / edges.size;
  const orientation = orientationStats(gray);
  const saturationSpread = saturationSpreadOf(proxy);
  const palette = paletteOf(proxy);
  const ground = figureGround(proxy);
  const strokes = strokeStats(gray, t);
  const texture = textureEnergy(gray);

  const isLineArt =
    bimodality > CLASSIFIER.lineArtBimodality &&
    modes.low < CLASSIFIER.lineArtDarkMode &&
    modes.high > CLASSIFIER.lineArtLightMode &&
    strokes.consistency >= CLASSIFIER.lineArtStrokeConsistency &&
    ground.coverage <= CLASSIFIER.lineArtMaxCoverage;
  const isHighTexture = edgeDensity > CLASSIFIER.highTextureEdgeDensity && bimodality <= CLASSIFIER.lineArtBimodality;
  const isFlatGraphic =
    !isLineArt &&
    !isHighTexture &&
    orientation.entropy < CLASSIFIER.flatGraphicEntropy &&
    palette.count <= CLASSIFIER.flatGraphicMaxColours;

  const separableSubject =
    ground.backgroundUniformity >= CLASSIFIER.cleanBackground &&
    ground.coverage >= CLASSIFIER.minSubjectCoverage &&
    ground.coverage <= CLASSIFIER.maxSubjectCoverage;

  const base = {
    bimodality,
    edgeDensity,
    orientationEntropy: orientation.entropy,
    saturationSpread,
    isLineArt,
    isHighTexture,
    isFlatGraphic,
    backgroundUniformity: ground.backgroundUniformity,
    subjectCoverage: ground.coverage,
    strokeWidthPx: strokes.meanWidth,
    strokeWidthConsistency: strokes.consistency,
    colourCount: palette.count,
    paletteFlatness: palette.flatness,
    orientationConcentration: orientation.concentration,
    dominantOrientation: orientation.dominant,
    textureEnergy: texture,
  };

  const span = gray.range();
  if (span.hi - span.lo < CLASSIFIER.blankRange) {
    return {
      ...base,
      suggestion: suggestedStyle(SourceKind.UNKNOWN),
      separableSubject: false,
      scores: NO_SCORES,
      kind: SourceKind.UNKNOWN,
      confidence: 0,
    };
  }

  const scores = score({
    bimodality,
    modeSplit: modes.high - modes.low,
    edgeDensity,
    orientationEntropy: orientation.entropy,
    colourCount: palette.count,
    paletteFlatness: palette.flatness,
    backgroundUniformity: ground.backgroundUniformity,
    subjectCoverage: ground.coverage,
    strokeConsistency: strokes.consistency,
    textureEnergy: texture,
    isLineArt,
    isHighTexture,
    isFlatGraphic,
  });
  const kind = winner(scores);

  return {
    ...base,
    suggestion: suggestedStyle(kind),
    separableSubject,
    scores,
    kind,
    confidence: Math.fround(confidenceOf(scores, kind)),
  };
}

export function kindOf(p: SourceProfile): SourceKind {
  if (p.kind !== undefined && p.kind !== SourceKind.UNKNOWN) return p.kind;
  if (p.isLineArt) return SourceKind.LINE_ART;
  if (p.isFlatGraphic) return SourceKind.FLAT_GRAPHIC;
  if (p.isHighTexture) return SourceKind.TEXTURED;
  return SourceKind.PHOTOGRAPH;
}

export function nameOf(kind: SourceKind): string {
  switch (kind) {
    case SourceKind.LINE_ART:
      return 'line art';
    case SourceKind.FLAT_GRAPHIC:
      return 'flat graphic';
    case SourceKind.TEXTURED:
      return 'textured surface';
    case SourceKind.SMOOTH_OBJECT:
      return 'object on a clean background';
    case SourceKind.PHOTOGRAPH:
      return 'photograph';
    default:
      return 'unclassified';
  }
}

export function confidenceOfProfile(p: SourceProfile): number {
  return typeof p.confidence === 'number' && Number.isFinite(p.confidence) ? p.confidence : 0;
}

export function figureGround(src: RgbaImage): FigureGround {
  const w = src.width;
  const h = src.height;
  const n = w * h;
  const px = src.pixels;
  const band = Math.max(1, Math.round(Math.min(w, h) * CLASSIFIER.borderBandFraction));

  let sumR = 0;
  let sumG = 0;
  let sumB = 0;
  let sumRR = 0;
  let sumGG = 0;
  let sumBB = 0;
  let ring = 0;
  for (let y = 0; y < h; y++) {
    const edgeRow = y < band || y >= h - band;
    const row = y * w;
    let x = 0;
    while (x < w) {
      if (!edgeRow && x === band && w - band > band) {
        x = w - band;
        continue;
      }
      const p = px[row + x];
      const r = (p >>> 16) & 0xff;
      const g = (p >>> 8) & 0xff;
      const b = p & 0xff;
      sumR += r;
      sumG += g;
      sumB += b;
      sumRR += r * r;
      sumGG += g * g;
      sumBB += b * b;
      ring++;
      x++;
    }
  }
  if (ring <= 0) return { backgroundUniformity: 0, coverage: 0 };

  const inv = 1 / ring;
  const mR = sumR * inv;
  const mG = sumG * inv;
  const mB = sumB * inv;
  const vR = Math.max(0, sumRR * inv - mR * mR);
  const vG = Math.max(0, sumGG * inv - mG * mG);
  const vB = Math.max(0, sumBB * inv - mB * mB);
  const sd = Math.sqrt((vR + vG + vB) / 3);
  const uniformity = clamp01(1 - sd / CLASSIFIER.ringSpreadFull);
  const tolerance = Math.min(
    CLASSIFIER.ringToleranceMax,
    CLASSIFIER.ringToleranceBase + CLASSIFIER.ringToleranceGain * sd,
  );
  const tolSq = tolerance * tolerance;

  let subject = 0;
  for (let i = 0; i < n; i++) {
    const p = px[i];
    if (((p >>> 24) & 0xff) < 128) continue;
    const dr = ((p >>> 16) & 0xff) - mR;
    const dg = ((p >>> 8) & 0xff) - mG;
    const db = (p & 0xff) - mB;
    if (dr * dr + dg * dg + db * db > tolSq) subject++;
  }
  return { backgroundUniformity: uniformity, coverage: n > 0 ? subject / n : 0 };
}

interface ClassMeans {
  readonly low: number;
  readonly high: number;
}

function classMeans(src: GrayF, t: number): ClassMeans {
  const d = src.data;
  let lowSum = 0;
  let lowN = 0;
  let highSum = 0;
  let highN = 0;
  for (let i = 0; i < d.length; i++) {
    const v = d[i];
    if (v <= t) {
      lowSum += v;
      lowN++;
    } else {
      highSum += v;
      highN++;
    }
  }
  return {
    low: lowN > 0 ? lowSum / lowN : 0,
    high: highN > 0 ? highSum / highN : 1,
  };
}

interface OrientationStats {
  readonly entropy: number;
  readonly concentration: number;
  readonly dominant: number;
}

function orientationGradients(src: GrayF): { gx: Float64Array; gy: Float64Array } {
  const w = src.width;
  const h = src.height;
  const d = src.data;
  const sigma = CLASSIFIER.orientationSigma;
  const radius = Math.max(1, Math.ceil(3 * sigma));
  const kernel = new Float64Array(2 * radius + 1);
  let weight = 0;
  for (let k = -radius; k <= radius; k++) {
    const v = Math.exp(-(k * k) / (2 * sigma * sigma));
    kernel[k + radius] = v;
    weight += v;
  }
  for (let k = 0; k < kernel.length; k++) kernel[k] /= weight;
  const across = new Float64Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let acc = 0;
      for (let k = -radius; k <= radius; k++) {
        const xx = Math.min(w - 1, Math.max(0, x + k));
        acc += kernel[k + radius] * d[y * w + xx];
      }
      across[y * w + x] = acc;
    }
  }
  const blurred = new Float64Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let acc = 0;
      for (let k = -radius; k <= radius; k++) {
        const yy = Math.min(h - 1, Math.max(0, y + k));
        acc += kernel[k + radius] * across[yy * w + x];
      }
      blurred[y * w + x] = acc;
    }
  }
  const gx = new Float64Array(w * h);
  const gy = new Float64Array(w * h);
  for (let y = 0; y < h; y++) {
    const up = Math.max(0, y - 1) * w;
    const row = y * w;
    const down = Math.min(h - 1, y + 1) * w;
    for (let x = 0; x < w; x++) {
      const left = Math.max(0, x - 1);
      const right = Math.min(w - 1, x + 1);
      gx[row + x] =
        (3 * (blurred[up + right] - blurred[up + left]) +
          10 * (blurred[row + right] - blurred[row + left]) +
          3 * (blurred[down + right] - blurred[down + left])) /
        32;
      gy[row + x] =
        (3 * (blurred[down + left] - blurred[up + left]) +
          10 * (blurred[down + x] - blurred[up + x]) +
          3 * (blurred[down + right] - blurred[up + right])) /
        32;
    }
  }
  return { gx, gy };
}

function orientationStats(src: GrayF): OrientationStats {
  const bins = CLASSIFIER.orientationBins;
  const g = orientationGradients(src);
  const gx = g.gx;
  const gy = g.gy;
  const hist = new Float64Array(bins);
  let total = 0;
  for (let i = 0; i < gx.length; i++) {
    const a = gx[i];
    const b = gy[i];
    const m = Math.sqrt(a * a + b * b);
    if (m <= CLASSIFIER.orientationFloor) continue;
    let ang = Math.atan2(b, a);
    if (ang < 0) ang += Math.PI;
    if (ang >= Math.PI) ang -= Math.PI;
    let bin = ((ang / Math.PI) * bins) | 0;
    if (bin >= bins) bin = bins - 1;
    hist[bin] += m;
    total += m;
  }
  if (total <= 0) return { entropy: 0, concentration: 0, dominant: 0 };

  let entropy = 0;
  for (let i = 0; i < bins; i++) {
    const p = hist[i] / total;
    if (p > 0) entropy -= p * Math.log(p);
  }

  let bestBin = 0;
  let bestMass = -1;
  for (let b = 0; b < bins; b++) {
    const prev = hist[(b + bins - 1) % bins];
    const next = hist[(b + 1) % bins];
    const mass = prev + hist[b] + next;
    if (mass > bestMass) {
      bestMass = mass;
      bestBin = b;
    }
  }
  return {
    entropy: clamp01(entropy / Math.log(bins)),
    concentration: clamp01(bestMass / total),
    dominant: ((bestBin + 0.5) / bins) * Math.PI,
  };
}

function saturationSpreadOf(src: RgbaImage): number {
  const p = src.pixels;
  const n = p.length;
  if (n === 0) return 0;
  const values = new Float64Array(n);
  let sum = 0;
  for (let i = 0; i < n; i++) {
    const v = p[i];
    const r = (v >>> 16) & 0xff;
    const g = (v >>> 8) & 0xff;
    const b = v & 0xff;
    const hi = Math.max(r, g, b);
    const lo = Math.min(r, g, b);
    const s = hi === 0 ? 0 : (hi - lo) / hi;
    values[i] = s;
    sum += s;
  }
  const mean = sum / n;
  let acc = 0;
  for (let i = 0; i < n; i++) {
    const d = values[i] - mean;
    acc += d * d;
  }
  const variance = acc / n;
  return variance > 0 ? Math.sqrt(variance) : 0;
}

interface Palette {
  readonly count: number;
  readonly flatness: number;
}

function paletteOf(src: RgbaImage): Palette {
  const counts = new Int32Array(4096);
  const p = src.pixels;
  for (let i = 0; i < p.length; i++) {
    const v = p[i];
    const r = (v >>> 20) & 0xf;
    const g = (v >>> 12) & 0xf;
    const b = (v >>> 4) & 0xf;
    counts[(r << 8) | (g << 4) | b]++;
  }
  const minCount = Math.max(1, Math.floor(p.length / 500));
  let used = 0;
  let t0 = 0;
  let t1 = 0;
  let t2 = 0;
  let t3 = 0;
  for (let i = 0; i < counts.length; i++) {
    const c = counts[i];
    if (c >= minCount) used++;
    if (c > t0) {
      t3 = t2;
      t2 = t1;
      t1 = t0;
      t0 = c;
    } else if (c > t1) {
      t3 = t2;
      t2 = t1;
      t1 = c;
    } else if (c > t2) {
      t3 = t2;
      t2 = c;
    } else if (c > t3) {
      t3 = c;
    }
  }
  return {
    count: used,
    flatness: p.length === 0 ? 0 : clamp01((t0 + t1 + t2 + t3) / p.length),
  };
}

interface StrokeStats {
  readonly meanWidth: number;
  readonly consistency: number;
}

function strokeStats(gray: GrayF, threshold: number): StrokeStats {
  const ink = fixed(gray, threshold, true);
  const on = ink.countTrue();
  if (on === 0 || on === ink.size) return { meanWidth: 0, consistency: 0 };

  const dt = Distance.euclidean(ink, true);
  const w = dt.width;
  const h = dt.height;
  let sum = 0;
  let sumSq = 0;
  let count = 0;
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const v = dt.get(x, y);
      if (v <= 0) continue;
      if (v < dt.clamped(x - 1, y) || v < dt.clamped(x + 1, y)) continue;
      if (v < dt.clamped(x, y - 1) || v < dt.clamped(x, y + 1)) continue;
      const width = 2 * v;
      sum += width;
      sumSq += width * width;
      count++;
    }
  }
  if (count <= 0) return { meanWidth: 0, consistency: 0 };
  const mean = sum / count;
  if (mean <= 0) return { meanWidth: 0, consistency: 0 };
  const variance = Math.max(0, sumSq / count - mean * mean);
  return { meanWidth: mean, consistency: clamp01(1 - Math.sqrt(variance) / mean) };
}

function textureEnergy(gray: GrayF): number {
  const w = gray.width;
  const h = gray.height;
  const n = w * h;
  if (n <= 0) return 0;
  const squares = new GrayF(w, h);
  for (let i = 0; i < n; i++) squares.data[i] = gray.data[i] * gray.data[i];
  const satV = summedAreaTable(gray);
  const satQ = summedAreaTable(squares);

  const varianceFloor = CLASSIFIER.textureLocalStddev * CLASSIFIER.textureLocalStddev;
  const radius = CLASSIFIER.textureRadius;
  let textured = 0;
  for (let y = 0; y < h; y++) {
    const y0 = Math.max(0, y - radius);
    const y1 = Math.min(h - 1, y + radius);
    for (let x = 0; x < w; x++) {
      const x0 = Math.max(0, x - radius);
      const x1 = Math.min(w - 1, x + radius);
      const area = (x1 - x0 + 1) * (y1 - y0 + 1);
      const mean = rectSum(satV, w, h, x0, y0, x1, y1) / area;
      const meanSq = rectSum(satQ, w, h, x0, y0, x1, y1) / area;
      if (meanSq - mean * mean > varianceFloor) textured++;
    }
  }
  return clamp01(textured / n);
}

interface ScoreInput {
  readonly bimodality: number;
  readonly modeSplit: number;
  readonly edgeDensity: number;
  readonly orientationEntropy: number;
  readonly colourCount: number;
  readonly paletteFlatness: number;
  readonly backgroundUniformity: number;
  readonly subjectCoverage: number;
  readonly strokeConsistency: number;
  readonly textureEnergy: number;
  readonly isLineArt: boolean;
  readonly isHighTexture: boolean;
  readonly isFlatGraphic: boolean;
}

function score(s: ScoreInput): ClassScores {
  let lineArt =
    (0.25 * ramp(s.bimodality, 0.55, 0.85) +
      0.22 * ramp(s.modeSplit, 0.25, 0.6) +
      0.35 * s.strokeConsistency +
      0.18 * ramp(s.paletteFlatness, 0.45, 0.95)) *
    (1 - ramp(s.subjectCoverage, 0.25, 0.45));

  let flatGraphic =
    0.3 * (1 - ramp(s.colourCount, 4, 40)) +
    0.3 * ramp(s.paletteFlatness, 0.4, 0.9) +
    0.2 * (1 - ramp(s.textureEnergy, 0.1, 0.45)) +
    0.2 * ramp(s.bimodality, 0.7, 0.9);

  let textured =
    0.35 * (1 - ramp(s.bimodality, 0.65, 0.85)) +
    0.35 * ramp(s.orientationEntropy, 0.85, 0.95) +
    0.3 * ramp(s.textureEnergy, 0.1, 0.3);

  const isolated =
    ramp(s.subjectCoverage, 0.02, 0.1) * (1 - ramp(s.subjectCoverage, 0.7, 0.95));
  const smoothObject =
    ramp(s.backgroundUniformity, 0.55, 0.9) *
    (0.35 * isolated +
      0.2 * (1 - ramp(s.textureEnergy, 0.12, 0.45)) +
      0.2 * (1 - ramp(s.edgeDensity, 0.08, 0.25)) +
      0.25 * (1 - ramp(s.paletteFlatness, 0.35, 0.85))) *
    (1 - ramp(s.paletteFlatness, 0.6, 0.9));

  const clutter =
    0.5 * (1 - s.backgroundUniformity) + 0.5 * ramp(s.edgeDensity, 0.05, 0.18);
  const photograph = 0.45 + 0.3 * clamp01(clutter);

  if (s.isLineArt) lineArt = Math.max(lineArt, 0.9);
  if (s.isHighTexture) textured = Math.max(textured, 0.75);
  if (s.isFlatGraphic) flatGraphic = Math.max(flatGraphic, 0.75);
  if (s.isLineArt) flatGraphic = Math.min(flatGraphic, 0.35);

  return {
    lineArt: clamp01(lineArt),
    flatGraphic: clamp01(flatGraphic),
    textured: clamp01(textured),
    smoothObject: clamp01(smoothObject),
    photograph: clamp01(photograph),
  };
}

function scoreOf(s: ClassScores, kind: SourceKind): number {
  switch (kind) {
    case SourceKind.LINE_ART:
      return s.lineArt;
    case SourceKind.FLAT_GRAPHIC:
      return s.flatGraphic;
    case SourceKind.TEXTURED:
      return s.textured;
    case SourceKind.SMOOTH_OBJECT:
      return s.smoothObject;
    case SourceKind.PHOTOGRAPH:
      return s.photograph;
    default:
      return 0;
  }
}

function winner(s: ClassScores): SourceKind {
  let best = SourceKind.PHOTOGRAPH;
  let bestScore = s.photograph;
  if (s.smoothObject > bestScore) {
    best = SourceKind.SMOOTH_OBJECT;
    bestScore = s.smoothObject;
  }
  if (s.textured > bestScore) {
    best = SourceKind.TEXTURED;
    bestScore = s.textured;
  }
  if (s.flatGraphic > bestScore) {
    best = SourceKind.FLAT_GRAPHIC;
    bestScore = s.flatGraphic;
  }
  if (s.lineArt > bestScore) best = SourceKind.LINE_ART;
  return best;
}

function confidenceOf(s: ClassScores, kind: SourceKind): number {
  const top = scoreOf(s, kind);
  if (top <= 0) return 0;
  let second = 0;
  for (const k of [
    SourceKind.LINE_ART,
    SourceKind.FLAT_GRAPHIC,
    SourceKind.TEXTURED,
    SourceKind.SMOOTH_OBJECT,
    SourceKind.PHOTOGRAPH,
  ]) {
    if (k === kind) continue;
    const v = scoreOf(s, k);
    if (v > second) second = v;
  }
  return clamp01(0.55 * top + 0.45 * clamp01((top - second) / top));
}
