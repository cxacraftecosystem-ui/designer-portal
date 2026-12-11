import { decodeRefusal, unreadableSizeSentence } from "./engine/decodeLimits";
import { RESOURCES } from "./engine/spec.generated";

export interface ImageSize {
  readonly width: number;
  readonly height: number;
}

export interface WorkingBitmap {
  readonly bitmap: ImageBitmap;
  readonly width: number;
  readonly height: number;
  readonly sourceWidth: number;
  readonly sourceHeight: number;
}

export interface DecodeRefused {
  readonly reason: string;
}

function u16be(b: Uint8Array, at: number): number {
  return (b[at] << 8) | b[at + 1];
}

function u16le(b: Uint8Array, at: number): number {
  return b[at] | (b[at + 1] << 8);
}

function u32be(b: Uint8Array, at: number): number {
  return ((b[at] << 24) | (b[at + 1] << 16) | (b[at + 2] << 8) | b[at + 3]) >>> 0;
}

function u32le(b: Uint8Array, at: number): number {
  return (b[at] | (b[at + 1] << 8) | (b[at + 2] << 16) | (b[at + 3] << 24)) >>> 0;
}

function i32le(b: Uint8Array, at: number): number {
  return b[at] | (b[at + 1] << 8) | (b[at + 2] << 16) | (b[at + 3] << 24);
}

function ascii(b: Uint8Array, at: number, text: string): boolean {
  if (at + text.length > b.length) return false;
  for (let i = 0; i < text.length; i++) if (b[at + i] !== text.charCodeAt(i)) return false;
  return true;
}

function sized(width: number, height: number, swap: boolean): ImageSize | null {
  if (!(width > 0) || !(height > 0)) return null;
  return swap ? { width: height, height: width } : { width, height };
}

function exifTurns(b: Uint8Array, start: number, end: number): boolean {
  const tiff = start + 6;
  if (tiff + 8 > end) return false;
  const little = ascii(b, tiff, "II");
  if (!little && !ascii(b, tiff, "MM")) return false;
  const u16 = (at: number) => (little ? u16le(b, at) : u16be(b, at));
  const u32 = (at: number) => (little ? u32le(b, at) : u32be(b, at));
  const ifd = tiff + u32(tiff + 4);
  if (ifd + 2 > end) return false;
  const count = u16(ifd);
  for (let i = 0; i < count; i++) {
    const entry = ifd + 2 + i * 12;
    if (entry + 12 > end) return false;
    if (u16(entry) === 0x0112) {
      const orientation = u16(entry + 8);
      return orientation >= 5 && orientation <= 8;
    }
  }
  return false;
}

function jpegSize(b: Uint8Array): ImageSize | null {
  let at = 2;
  let turned = false;
  while (at + 4 <= b.length) {
    if (b[at] !== 0xff) return null;
    let marker = b[at + 1];
    while (marker === 0xff && at + 2 < b.length) {
      at++;
      marker = b[at + 1];
    }
    at += 2;
    if (marker === 0xd8 || marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7)) continue;
    if (marker === 0xd9 || marker === 0xda || at + 2 > b.length) return null;
    const length = u16be(b, at);
    const isFrame = marker >= 0xc0 && marker <= 0xcf && marker !== 0xc4 && marker !== 0xc8 && marker !== 0xcc;
    if (isFrame) {
      if (at + 7 > b.length) return null;
      return sized(u16be(b, at + 5), u16be(b, at + 3), turned);
    }
    if (marker === 0xe1 && ascii(b, at + 2, "Exif\0\0")) turned = exifTurns(b, at + 2, Math.min(b.length, at + length));
    at += length;
  }
  return null;
}

function webpSize(b: Uint8Array): ImageSize | null {
  if (ascii(b, 12, "VP8X") && b.length >= 30) {
    return sized(1 + (b[24] | (b[25] << 8) | (b[26] << 16)), 1 + (b[27] | (b[28] << 8) | (b[29] << 16)), false);
  }
  if (ascii(b, 12, "VP8L") && b.length >= 25) {
    const b0 = b[21];
    const b1 = b[22];
    const b2 = b[23];
    const b3 = b[24];
    return sized(1 + (((b1 & 0x3f) << 8) | b0), 1 + (((b3 & 0x0f) << 10) | (b2 << 2) | ((b1 & 0xc0) >> 6)), false);
  }
  if (ascii(b, 12, "VP8 ") && b.length >= 30) {
    return sized(u16le(b, 26) & 0x3fff, u16le(b, 28) & 0x3fff, false);
  }
  return null;
}

function isobmffSize(b: Uint8Array): ImageSize | null {
  let best: ImageSize | null = null;
  let turned = false;
  for (let at = 4; at + 5 <= b.length; at++) {
    if (at + 16 <= b.length && ascii(b, at, "ispe")) {
      const width = u32be(b, at + 8);
      const height = u32be(b, at + 12);
      if (width > 0 && height > 0 && (best === null || width * height > best.width * best.height)) {
        best = { width, height };
      }
    } else if (ascii(b, at, "irot")) {
      turned = (b[at + 4] & 1) === 1;
    }
  }
  return best === null ? null : sized(best.width, best.height, turned);
}

export function sniffImageSize(b: Uint8Array): ImageSize | null {
  if (b.length >= 4 && b[0] === 0xff && b[1] === 0xd8) return jpegSize(b);
  if (b.length >= 24 && b[0] === 0x89 && ascii(b, 1, "PNG")) return sized(u32be(b, 16), u32be(b, 20), false);
  if (b.length >= 10 && (ascii(b, 0, "GIF87a") || ascii(b, 0, "GIF89a"))) return sized(u16le(b, 6), u16le(b, 8), false);
  if (b.length >= 26 && ascii(b, 0, "BM")) {
    if (u32le(b, 14) === 12) return sized(u16le(b, 18), u16le(b, 20), false);
    return sized(Math.abs(i32le(b, 18)), Math.abs(i32le(b, 22)), false);
  }
  if (b.length >= 16 && ascii(b, 0, "RIFF") && ascii(b, 8, "WEBP")) return webpSize(b);
  if (b.length >= 12 && ascii(b, 4, "ftyp")) return isobmffSize(b);
  return null;
}

export async function readImageSize(file: Blob): Promise<ImageSize | null> {
  const head = new Uint8Array(await file.slice(0, RESOURCES.decode.headerBytes).arrayBuffer());
  return sniffImageSize(head);
}

export function fitLongEdge(size: ImageSize, maxEdge: number): ImageSize {
  const scale = Math.min(1, maxEdge / Math.max(size.width, size.height));
  if (scale >= 1) return size;
  return {
    width: Math.max(1, Math.round(size.width * scale)),
    height: Math.max(1, Math.round(size.height * scale)),
  };
}

export async function decodeAtWorkingSize(file: Blob, maxEdge: number): Promise<WorkingBitmap | DecodeRefused> {
  const size = await readImageSize(file);
  if (size === null) return { reason: unreadableSizeSentence() };
  const refusal = decodeRefusal(size.width, size.height);
  if (refusal !== null) return { reason: refusal };
  const target = fitLongEdge(size, maxEdge);
  const bitmap =
    target.width === size.width && target.height === size.height
      ? await createImageBitmap(file, { imageOrientation: "from-image" })
      : await createImageBitmap(file, {
          imageOrientation: "from-image",
          resizeWidth: target.width,
          resizeHeight: target.height,
          resizeQuality: "high",
        });
  return { bitmap, width: bitmap.width, height: bitmap.height, sourceWidth: size.width, sourceHeight: size.height };
}

export function isRefused(outcome: WorkingBitmap | DecodeRefused): outcome is DecodeRefused {
  return "reason" in outcome;
}
