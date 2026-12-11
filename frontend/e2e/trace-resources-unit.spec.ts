import { expect, test } from "@playwright/test";

import {
  decodeRefusal,
  memoryRefusal,
  predictPeakBytes,
  proxyPixels,
  webBudgetBytes,
  workingPixelsFor
} from "@/lib/trace/engine/resources";
import { RESOURCES } from "@/lib/trace/engine/spec.generated";
import { fitLongEdge, sniffImageSize } from "@/lib/trace/imageDecode";
import { admissionRefusal } from "@/lib/trace/traceClient";

function bytes(...parts: (number[] | string)[]): Uint8Array {
  const out: number[] = [];
  for (const part of parts) {
    if (typeof part === "string") for (const c of part) out.push(c.charCodeAt(0));
    else out.push(...part);
  }
  return Uint8Array.from(out);
}

const be32 = (v: number) => [(v >>> 24) & 255, (v >>> 16) & 255, (v >>> 8) & 255, v & 255];
const le32 = (v: number) => [v & 255, (v >>> 8) & 255, (v >>> 16) & 255, (v >>> 24) & 255];
const be16 = (v: number) => [(v >>> 8) & 255, v & 255];
const le16 = (v: number) => [v & 255, (v >>> 8) & 255];

function jpeg(width: number, height: number, orientation: number | null): Uint8Array {
  const parts: (number[] | string)[] = [[0xff, 0xd8]];
  if (orientation !== null) {
    const tiff = bytes("MM", [0, 42], be32(8), be16(1), be16(0x0112), be16(3), be32(1), be16(orientation), [0, 0], be32(0));
    parts.push([0xff, 0xe1], be16(2 + 6 + tiff.length), "Exif", [0, 0], Array.from(tiff));
  }
  parts.push([0xff, 0xdb], be16(4), [0, 0]);
  parts.push([0xff, 0xc2], be16(11), [8], be16(height), be16(width), [1, 1, 0x11, 0]);
  return bytes(...parts);
}

test("the header sniffer reads every format the tracer accepts without decoding", () => {
  expect(sniffImageSize(bytes([0x89], "PNG\r\n\x1a\n", be32(13), "IHDR", be32(40000), be32(30000)))).toEqual({ width: 40000, height: 30000 });
  expect(sniffImageSize(jpeg(4032, 3024, null))).toEqual({ width: 4032, height: 3024 });
  expect(sniffImageSize(jpeg(4032, 3024, 6))).toEqual({ width: 3024, height: 4032 });
  expect(sniffImageSize(jpeg(4032, 3024, 3))).toEqual({ width: 4032, height: 3024 });
  expect(sniffImageSize(bytes("GIF89a", le16(640), le16(480)))).toEqual({ width: 640, height: 480 });
  expect(sniffImageSize(bytes("BM", le32(0), le32(0), le32(54), le32(40), le32(800), le32(-600 >>> 0), [0, 0]))).toEqual({ width: 800, height: 600 });
  expect(sniffImageSize(bytes("RIFF", le32(0), "WEBP", "VP8X", le32(10), le32(0), [0x7f, 0x0c, 0], [0xff, 0x09, 0]))).toEqual({ width: 3200, height: 2560 });
  const heic = bytes(be32(24), "ftypheic", be32(0), "mif1heic", be32(20), "ispe", be32(0), be32(8000), be32(6000), be32(9), "irot", [1]);
  expect(sniffImageSize(heic)).toEqual({ width: 6000, height: 8000 });
  expect(sniffImageSize(bytes("not an image at all"))).toBeNull();
  expect(sniffImageSize(bytes([0xff, 0xd8, 0xff, 0xda, 0, 2]))).toBeNull();
});

test("an image bomb is refused with a sentence that says what to do", () => {
  const d = RESOURCES.decode;
  expect(decodeRefusal(4000, 3000)).toBeNull();
  const side = Math.ceil(Math.sqrt(d.maxSourcePixels)) + 1;
  const refusal = decodeRefusal(side, side);
  expect(refusal).toBe(
    d.tooLarge.replace("{width}", String(side)).replace("{height}", String(side)).replace("{edge}", String(d.suggestedLongEdge))
  );
  expect(refusal).toContain(`${d.suggestedLongEdge} px on the long side`);
  expect(decodeRefusal(d.maxSourceEdge + 1, 10)).not.toBeNull();
  expect(fitLongEdge({ width: 8000, height: 6000 }, 4096)).toEqual({ width: 4096, height: 3072 });
});

test("the memory model admits ordinary traces and refuses one that cannot fit, in the shared wording", () => {
  const model = RESOURCES.memoryModel;
  for (const engine of Object.keys(model.perWorkingPixel)) {
    const s = 2000 * 1500;
    const w = workingPixelsFor(2000, 1500, 1024);
    const perWorking = (model.perWorkingPixel as Record<string, number>)[engine];
    expect(perWorking).toBeGreaterThan(0);
    const expected = Math.ceil(
      (model.perSourcePixel * s + Math.max(model.perProxyPixel * proxyPixels(s), perWorking * w)) * model.margin
    );
    expect(predictPeakBytes(engine, s, w)).toBe(expected);
  }
  expect(memoryRefusal(100 * 1048576, 200 * 1048576)).toBeNull();
  expect(memoryRefusal(300 * 1048576, 200 * 1048576)).toBe(
    RESOURCES.admission.refusal.replace("{need}", "300").replace("{have}", "200")
  );
  expect(webBudgetBytes(undefined)).toBe(RESOURCES.admission.webDefaultBudgetBytes);
  expect(webBudgetBytes(4)).toBe(Math.floor(4 * 1073741824 * RESOURCES.admission.webDeviceMemoryFraction));
  expect(webBudgetBytes(64)).toBe(RESOURCES.admission.webMaxBudgetBytes);
  expect(admissionRefusal(1200, 900, {}, 8)).toBeNull();
  const refused = admissionRefusal(16000, 12000, { preprocess: { workingLongEdge: 16000 } }, 0.5);
  expect(refused).not.toBeNull();
  expect(refused).toMatch(/^This trace needs about \d+ MB of memory and this device can spare about \d+ MB/);
});
