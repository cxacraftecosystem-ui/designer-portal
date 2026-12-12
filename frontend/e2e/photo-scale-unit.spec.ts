import { expect, test } from "@playwright/test";

import { NOT_TO_SCALE, exportSizeLabel, scaleFromReference } from "@/lib/photoScale";
import { VERB_LINE, type FlatGeometry, type SvgInput } from "@/components/sketches/upload/geometryToSvg";
import {
  exportSvgFile,
  exportTraceSvgFile,
  exportVectorFile,
  isExported
} from "@/components/sketches/upload/traceExport";
import {
  PERSPECTIVE_SKIPPED_PREFIX,
  engineRectified,
  traceFrameSteps,
  traceWorkingScale
} from "@/components/sketches/upload/traceScale";

const NOTE = "Traced on the device from sheet.png by the Design & Prototype Workshop portal.";

function fixture(width = 1000, height = 705): SvgInput {
  const geometry: FlatGeometry = {
    coords: new Float32Array([2, 2, width - 2, 2, width - 2, height - 2]),
    verbs: new Uint8Array([VERB_LINE, VERB_LINE]),
    verbStarts: new Uint32Array([0, 2]),
    coordStarts: new Uint32Array([0, 6]),
    closed: new Uint8Array([0]),
    styleTable: [
      {
        stroke: 0xff000000,
        strokeWidth: 1.5,
        fill: null,
        fillRule: "NONZERO",
        cap: "ROUND",
        join: "ROUND",
        miterLimit: 4,
        opacity: 1
      }
    ],
    styleIndex: new Uint32Array([0])
  };
  return { geometry, width, height, background: null };
}

function traced(width: number, perspectiveCorrect = false, notes: string[] = []) {
  return { width, height: width, notes, appliedParams: { preprocess: { perspectiveCorrect } } };
}

test("a reference gives millimetres per photo pixel, and nothing for a reference that cannot be one", () => {
  expect(scaleFromReference(1000, 210)).toEqual({ mmPerPx: 0.21, plane: "PHOTO" });
  expect(scaleFromReference(0, 210)).toBeNull();
  expect(scaleFromReference(-4, 210)).toBeNull();
  expect(scaleFromReference(1000, 0)).toBeNull();
  expect(scaleFromReference(Number.NaN, 210)).toBeNull();
  expect(scaleFromReference(1000, Number.POSITIVE_INFINITY)).toBeNull();
});

test("the export label is the physical size under a scale and Not to scale without one", () => {
  expect(NOT_TO_SCALE).toBe("Not to scale");
  expect(exportSizeLabel(1000, 705, 0.21)).toBe("210 × 148 mm");
  expect(exportSizeLabel(40, 30, 0.2)).toBe("8 × 6 mm");
  expect(exportSizeLabel(1000, 705, null)).toBe(NOT_TO_SCALE);
  expect(exportSizeLabel(1000, 705, 0)).toBe(NOT_TO_SCALE);
  expect(exportSizeLabel(0, 705, 0.21)).toBe(NOT_TO_SCALE);
});

test("the decode resize, the frame crop and the engine compose to millimetres per working pixel", () => {
  const scale = scaleFromReference(400, 40);
  const decoded = { width: 2000, height: 1500, sourceWidth: 4000, sourceHeight: 3000 };
  expect(traceFrameSteps(decoded, null, false, 2000)).toEqual([{ kind: "resize", factor: 0.5 }]);
  expect(traceWorkingScale(scale, decoded, null, traced(2000))).toBeCloseTo(0.2, 12);

  const framed = { width: 800, height: 600, crop: { width: 800, height: 600 } };
  expect(traceFrameSteps(decoded, framed, false, 800)).toEqual([{ kind: "resize", factor: 0.5 }, { kind: "crop" }]);
  expect(traceWorkingScale(scale, decoded, framed, traced(800))).toBeCloseTo(0.2, 12);

  const whole = { width: 1200, height: 900, sourceWidth: 1200, sourceHeight: 900 };
  expect(traceWorkingScale(scale, whole, null, traced(1200))).toBeCloseTo(0.1, 12);
  expect(traceWorkingScale(scale, whole, null, traced(600))).toBeCloseTo(0.2, 12);
});

test("an engine rectification ends a photo-plane scale; a skipped one keeps it", () => {
  const scale = scaleFromReference(400, 40);
  const decoded = { width: 1200, height: 900, sourceWidth: 1200, sourceHeight: 900 };
  expect(engineRectified(traced(1200, false))).toBe(false);
  expect(engineRectified(traced(1200, true))).toBe(true);
  const skipped = traced(1200, true, [`${PERSPECTIVE_SKIPPED_PREFIX}, so perspective correction was skipped.`]);
  expect(engineRectified(skipped)).toBe(false);
  expect(traceWorkingScale(scale, decoded, null, traced(1100, true))).toBeNull();
  expect(traceWorkingScale(scale, decoded, null, skipped)).toBeCloseTo(0.1, 12);
  expect(traceWorkingScale(null, decoded, null, traced(1200))).toBeNull();
});

test("the SVG is sized in millimetres under a scale and unchanged to the byte without one", async () => {
  const input = fixture();
  const plain = await exportSvgFile(input, "sheet.png", NOTE).file.text();
  const unscaled = await exportTraceSvgFile(input, "sheet.png", NOTE, {}, null);
  expect(isExported(unscaled)).toBe(true);
  if (!isExported(unscaled)) return;
  expect(await unscaled.file.text()).toBe(plain);

  const scaled = await exportTraceSvgFile(input, "sheet.png", NOTE, {}, 0.21);
  expect(isExported(scaled)).toBe(true);
  if (!isExported(scaled)) return;
  const svg = await scaled.file.text();
  expect(scaled.file.name).toBe(unscaled.file.name);
  expect(svg).toContain('width="210mm"');
  expect(svg).toContain('height="148.05mm"');
  expect(svg).toContain('viewBox="0 0 1000 705"');
});

test("PDF, EPS and DXF carry the scale, and stay as they were without one", async () => {
  const input = fixture();
  for (const id of ["pdf", "eps", "dxf"] as const) {
    const before = await exportVectorFile(id, input, "sheet.png", NOTE);
    const unscaled = await exportVectorFile(id, input, "sheet.png", NOTE, {}, null);
    const scaled = await exportVectorFile(id, input, "sheet.png", NOTE, {}, 0.21);
    expect(isExported(before) && isExported(unscaled) && isExported(scaled)).toBe(true);
    if (!isExported(before) || !isExported(unscaled) || !isExported(scaled)) continue;
    const plain = await before.file.text();
    expect(await unscaled.file.text()).toBe(plain);
    const text = await scaled.file.text();
    expect(text, `${id} ignored the scale`).not.toBe(plain);
    if (id === "dxf") {
      expect(text).toMatch(/\$INSUNITS\s+70\s+4/);
    }
    if (id === "pdf") {
      expect(text).toMatch(/\/MediaBox \[0 0 595\.2\d* 419\.6\d*\]/);
    }
  }
});
