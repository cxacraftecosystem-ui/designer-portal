import { CLEAN_PHOTO_JPEG_QUALITY, CancellationToken, CancelledError, Pipeline, RgbaImage, cleanPhoto } from '../engine';
import type { TraceResult, VecShape, VecStyle } from '../engine';
import { VERB_CUBIC, VERB_LINE, VERB_QUAD, transfersOfResult } from './protocol';
import type { FromWorker, SerializedGeometry, SerializedTraceResult, ToWorker } from './protocol';
import { installUnthrottledTimers } from './unthrottledTimers';
import { learnedCleanPhoto, prepareLearnedEdges, probeLearnedDenoise } from '../models/learned';

installUnthrottledTimers();

const PREVIEW_LONG_EDGE = 720;

interface WorkerScope {
  postMessage(message: FromWorker, options?: { transfer: ArrayBuffer[] }): void;
  addEventListener(type: 'message', listener: (event: MessageEvent) => void): void;
}

const scope = globalThis as unknown as WorkerScope;

let active: { readonly id: number; readonly token: CancellationToken } | null = null;

let pending: Extract<ToWorker, { type: 'trace' }> | null = null;

let draining = false;

scope.addEventListener('message', (event: MessageEvent) => {
  const msg = event.data as ToWorker;
  if (msg === null || typeof msg !== 'object') return;

  if (msg.type === 'cancel') {
    if (active !== null && active.id === msg.requestId) active.token.cancel();
    if (pending !== null && pending.requestId === msg.requestId) pending = null;
    return;
  }

  if (msg.type === 'clean') {
    void runClean(msg);
    return;
  }

  if (msg.type === 'probe-denoise') {
    void runProbe(msg);
    return;
  }

  if (msg.type === 'trace') {
    if (active !== null) active.token.cancel();
    pending = msg;
    if (!draining) void drain();
  }
});

async function drain(): Promise<void> {
  draining = true;
  try {
    while (pending !== null) {
      const msg = pending;
      pending = null;
      await runOne(msg);
    }
  } finally {
    draining = false;
  }
}

async function runOne(msg: Extract<ToWorker, { type: 'trace' }>): Promise<void> {
  const token = new CancellationToken();
  active = { id: msg.requestId, token };
  try {
    const src = decode(msg.image.width, msg.image.height, msg.image.data);
    await prepareLearnedEdges(msg.params, token);
    if (token.isCancelled) return;

    const result = msg.preview
      ?
        await Pipeline.runPreview(src, msg.params, PREVIEW_LONG_EDGE, token)
      : await Pipeline.run(
          src,
          msg.params,
          (stageId: string, label: string, fraction: number) => {
            if (token.isCancelled) return;
            scope.postMessage({
              type: 'progress',
              requestId: msg.requestId,
              stageId,
              label,
              fraction,
            });
          },
          token,
          true,
        );

    if (token.isCancelled) return;

    const serialized = serialize(result);
    scope.postMessage(
      {
        type: 'done',
        requestId: msg.requestId,
        result: serialized,
        preview: msg.preview,
      },
      { transfer: transfersOfResult(serialized) },
    );
  } catch (err) {
    if (err instanceof CancelledError || token.isCancelled) return;
    scope.postMessage({ type: 'error', requestId: msg.requestId, message: sentenceFor(err) });
  } finally {
    active = null;
  }
}

async function pixelsOfFile(file: Blob): Promise<RgbaImage> {
  if (typeof OffscreenCanvas === 'undefined' || typeof createImageBitmap === 'undefined') {
    throw new Error('This browser cannot open photos in the background, so the photo was not cleaned.');
  }
  const bitmap = await createImageBitmap(file);
  try {
    const canvas = new OffscreenCanvas(bitmap.width, bitmap.height);
    const context = canvas.getContext('2d');
    if (context === null) throw new Error('This browser cannot draw the photo, so it was not cleaned.');
    context.drawImage(bitmap, 0, 0);
    return RgbaImage.fromImageData(context.getImageData(0, 0, bitmap.width, bitmap.height));
  } finally {
    bitmap.close();
  }
}

function bytesOf(image: RgbaImage): Uint8ClampedArray<ArrayBuffer> {
  const px = image.pixels;
  const bytes = new Uint8ClampedArray(new ArrayBuffer(px.length * 4));
  for (let i = 0; i < px.length; i++) {
    const v = px[i];
    const o = i * 4;
    bytes[o] = (v >>> 16) & 0xff;
    bytes[o + 1] = (v >>> 8) & 0xff;
    bytes[o + 2] = v & 0xff;
    bytes[o + 3] = (v >>> 24) & 0xff;
  }
  return bytes;
}

async function jpegOf(image: RgbaImage): Promise<Blob> {
  const canvas = new OffscreenCanvas(image.width, image.height);
  const context = canvas.getContext('2d');
  if (context === null) throw new Error('This browser cannot draw the photo, so it was not cleaned.');
  context.putImageData(new ImageData(bytesOf(image), image.width, image.height), 0, 0);
  return canvas.convertToBlob({ type: 'image/jpeg', quality: CLEAN_PHOTO_JPEG_QUALITY / 100 });
}

async function runClean(msg: Extract<ToWorker, { type: 'clean' }>): Promise<void> {
  try {
    const src =
      msg.file !== null
        ? await pixelsOfFile(msg.file)
        : msg.image !== null
          ? decode(msg.image.width, msg.image.height, msg.image.data)
          : null;
    if (src === null) throw new Error('No photo was given, so there is nothing to clean.');
    const { image, report } = msg.learned
      ? await learnedCleanPhoto(src, msg.options, new CancellationToken(), (done, total) =>
          scope.postMessage({ type: 'clean-progress', requestId: msg.requestId, done, total }),
        )
      : cleanPhoto(src, msg.options);
    if (msg.encode) {
      const blob = await jpegOf(image);
      scope.postMessage({ type: 'cleaned', requestId: msg.requestId, image: null, blob, report });
      return;
    }
    const data = bytesOf(image).buffer as ArrayBuffer;
    scope.postMessage(
      {
        type: 'cleaned',
        requestId: msg.requestId,
        image: { width: image.width, height: image.height, data },
        blob: null,
        report,
      },
      { transfer: [data] },
    );
  } catch (err) {
    scope.postMessage({ type: 'error', requestId: msg.requestId, message: sentenceFor(err) });
  }
}

async function runProbe(msg: Extract<ToWorker, { type: 'probe-denoise' }>): Promise<void> {
  try {
    const probe = await probeLearnedDenoise(msg.width, msg.height);
    scope.postMessage({ type: 'denoise-probe', requestId: msg.requestId, probe });
  } catch {
    scope.postMessage({ type: 'denoise-probe', requestId: msg.requestId, probe: null });
  }
}

function decode(width: number, height: number, data: ArrayBuffer): RgbaImage {
  const w = Math.trunc(width);
  const h = Math.trunc(height);
  if (!(w > 0) || !(h > 0)) {
    throw new Error('That image has no pixels, so there is nothing to trace.');
  }
  const bytes = new Uint8ClampedArray(data);
  if (bytes.length < w * h * 4) {
    throw new Error('The image data arrived incomplete. Reload the page and open the image again.');
  }
  return RgbaImage.fromImageData({ data: bytes, width: w, height: h });
}

function serializeGeometry(result: TraceResult): SerializedGeometry {
  const shapes: VecShape[] = [];
  for (const layer of result.document.layers) {
    for (const shape of layer.shapes) shapes.push(shape);
  }

  let segTotal = 0;
  let coordTotal = 0;
  for (const shape of shapes) {
    const segs = shape.path.segments;
    segTotal += segs.length;
    coordTotal += 2;
    for (let i = 0; i < segs.length; i++) {
      const kind = segs[i].kind;
      coordTotal += kind === 'line' ? 2 : kind === 'quad' ? 4 : 6;
    }
  }

  const coords = new Float32Array(coordTotal);
  const verbs = new Uint8Array(segTotal);
  const verbStarts = new Uint32Array(shapes.length + 1);
  const coordStarts = new Uint32Array(shapes.length + 1);
  const closed = new Uint8Array(shapes.length);
  const styleIndex = new Uint32Array(shapes.length);
  const runStart = new Uint32Array(shapes.length);
  const styleTable: VecStyle[] = [];
  const styleKeys = new Map<string, number>();

  let v = 0;
  let c = 0;
  for (let s = 0; s < shapes.length; s++) {
    const shape = shapes[s];
    verbStarts[s] = v;
    coordStarts[s] = c;
    closed[s] = shape.path.closed ? 1 : 0;
    runStart[s] = s > 0 && shape.path.id !== '' && shapes[s - 1].path.id === shape.path.id ? runStart[s - 1] : s;

    const key = styleKeyOf(shape.style);
    let index = styleKeys.get(key);
    if (index === undefined) {
      index = styleTable.length;
      styleTable.push(shape.style);
      styleKeys.set(key, index);
    }
    styleIndex[s] = index;

    coords[c++] = shape.path.start.x;
    coords[c++] = shape.path.start.y;
    for (const seg of shape.path.segments) {
      if (seg.kind === 'line') {
        verbs[v++] = VERB_LINE;
        coords[c++] = seg.to.x;
        coords[c++] = seg.to.y;
      } else if (seg.kind === 'quad') {
        verbs[v++] = VERB_QUAD;
        coords[c++] = seg.c.x;
        coords[c++] = seg.c.y;
        coords[c++] = seg.to.x;
        coords[c++] = seg.to.y;
      } else {
        verbs[v++] = VERB_CUBIC;
        coords[c++] = seg.c1.x;
        coords[c++] = seg.c1.y;
        coords[c++] = seg.c2.x;
        coords[c++] = seg.c2.y;
        coords[c++] = seg.to.x;
        coords[c++] = seg.to.y;
      }
    }
  }
  verbStarts[shapes.length] = v;
  coordStarts[shapes.length] = c;

  return { coords, verbs, verbStarts, coordStarts, closed, styleTable, styleIndex, runStart };
}

function styleKeyOf(style: VecStyle): string {
  return [
    style.stroke,
    style.strokeWidth,
    style.fill,
    style.fillRule,
    style.cap,
    style.join,
    style.miterLimit,
    style.opacity,
  ].join('|');
}

function serialize(result: TraceResult): SerializedTraceResult {
  const doc = result.document;
  return {
    geometry: serializeGeometry(result),
    background: doc.background,
    width: doc.width,
    height: doc.height,
    workingWidth: result.workingWidth,
    workingHeight: result.workingHeight,
    shapeCount: doc.shapeCount(),
    nodeCount: doc.nodeCount(),
    stages: result.stages.map((s) => ({ id: s.id, label: s.label, millis: s.millis, peakBytes: s.peakBytes })),
    totalMillis: result.totalMillis,
    notes: result.notes.slice(),
    profile: result.profile === null ? null : { ...result.profile },
    appliedParams: result.appliedParams,
    rectified: result.rectified,
    autoSubjectId: result.autoSubjectId,
  };
}

function sentenceFor(err: unknown): string {
  if (err instanceof RangeError) {
    return (
      'That image needs more memory than this browser will give the page. Lower the trace resolution, ' +
      'or open a smaller copy of the image.'
    );
  }
  const detail = err instanceof Error && typeof err.message === 'string' ? err.message.trim() : '';
  if (detail.length > 0 && detail.length <= 160) return `The trace could not finish: ${detail}`;
  return 'The trace could not finish. Try a different edge engine, or a lower trace resolution.';
}
