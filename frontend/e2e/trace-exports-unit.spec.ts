import { expect, test } from "@playwright/test";
import { createHash } from "node:crypto";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { inflateSync } from "node:zlib";

import { RgbaImage } from "@/lib/trace/engine/buffers";
import { ExportFormat, ExportOptions, exportDocument } from "@/lib/trace/engine/exportFormats";
import { withOverrides, type TraceParamsInput } from "@/lib/trace/engine/params";
import { run } from "@/lib/trace/engine/pipeline";
import { decodeDocument } from "@/lib/trace/engine/project";
import * as Styles from "@/lib/trace/engine/styles";
import * as Subjects from "@/lib/trace/engine/subjects";
import { engineSteps, workingScale, type FrameStep, type PhotoScale } from "@/lib/trace/engine/trueScale";

const CONFORMANCE = path.resolve(process.cwd(), "..", "trace-engine", "conformance");
const WRITE_TO = process.env.TRACE_CONFORMANCE_WRITE ?? "";
const EXPECTED_DIR =
  WRITE_TO === "" || WRITE_TO === "1"
    ? path.join(CONFORMANCE, "expected")
    : path.resolve(process.cwd(), WRITE_TO);
const EXPECTED_FILE = path.join(EXPECTED_DIR, "exports.json");
const FORMATS = [ExportFormat.SVG, ExportFormat.DXF, ExportFormat.PDF, ExportFormat.EPS] as const;

interface Physical {
  readonly svg: readonly [string, string];
  readonly pdf?: string;
  readonly eps?: string;
  readonly dxf?: readonly [string, string];
}

interface ExportCase {
  readonly id: string;
  readonly document: string;
  readonly mmPerPx: number | null;
  readonly physical: Physical | null;
}

interface TracedCase {
  readonly id: string;
  readonly fixture: string;
  readonly scale: PhotoScale;
  readonly steps: readonly FrameStep[];
  readonly mmPerPx: number | null;
  readonly physical: Physical | null;
}

interface Fixture {
  readonly id: string;
  readonly width: number;
  readonly height: number;
  readonly input: string;
  readonly style: string;
  readonly subject: string | null;
  readonly overrides: TraceParamsInput;
}

const spec = JSON.parse(readFileSync(path.join(CONFORMANCE, "exports.json"), "utf8")) as {
  documents: Record<string, unknown>;
  cases: ExportCase[];
  traced: TracedCase[];
};
const fixtures = (
  JSON.parse(readFileSync(path.join(CONFORMANCE, "fixtures.json"), "utf8")) as { fixtures: Fixture[] }
).fixtures;

function sha(bytes: Uint8Array): string {
  return createHash("sha256").update(bytes).digest("hex");
}

function text(bytes: Uint8Array): string {
  return new TextDecoder().decode(bytes);
}

function svgSize(bytes: Uint8Array): [string, string] {
  const m = /<svg [^>]*width="([^"]+)" height="([^"]+)"/.exec(text(bytes));
  return m === null ? ["", ""] : [m[1], m[2]];
}

function pdfMediaBox(bytes: Uint8Array): string {
  const m = /\/MediaBox \[([^\]]+)\]/.exec(text(bytes));
  return m === null ? "" : m[1];
}

function epsBoundingBox(bytes: Uint8Array): string {
  const m = /%%BoundingBox: ([^\n]+)/.exec(text(bytes));
  return m === null ? "" : m[1];
}

function dxfExtMax(bytes: Uint8Array): [string, string] {
  const lines = text(bytes).split("\r\n");
  const at = lines.indexOf("$EXTMAX");
  return at < 0 ? ["", ""] : [lines[at + 2], lines[at + 4]];
}

function dxfUnits(bytes: Uint8Array): string | null {
  const lines = text(bytes).split("\r\n");
  const at = lines.indexOf("$INSUNITS");
  return at < 0 ? null : lines[at + 2];
}

function exportAll(doc: ReturnType<typeof decodeDocument>, mmPerPx: number | null): Record<string, Uint8Array> {
  const out: Record<string, Uint8Array> = {};
  for (const format of FORMATS) {
    out[format] = exportDocument(doc, null, new ExportOptions({ format, mmPerPx }));
  }
  return out;
}

function assertPhysical(where: string, bytes: Record<string, Uint8Array>, physical: Physical): void {
  expect(svgSize(bytes.SVG), `${where} SVG size`).toEqual(physical.svg);
  if (physical.pdf !== undefined) expect(pdfMediaBox(bytes.PDF), `${where} PDF page`).toBe(physical.pdf);
  if (physical.eps !== undefined) expect(epsBoundingBox(bytes.EPS), `${where} EPS box`).toBe(physical.eps);
  if (physical.dxf !== undefined) expect(dxfExtMax(bytes.DXF), `${where} DXF extent`).toEqual(physical.dxf);
  expect(dxfUnits(bytes.DXF), `${where} DXF units`).toBe("4");
}

function decodeInput(fixture: Fixture): RgbaImage {
  const raw = inflateSync(readFileSync(path.join(CONFORMANCE, fixture.input)));
  expect(raw.subarray(0, 4).toString("latin1")).toBe("TRC1");
  const width = raw.readUInt32LE(4);
  const height = raw.readUInt32LE(8);
  const pixels = new Uint32Array(width * height);
  for (let i = 0; i < pixels.length; i++) {
    const o = 12 + 4 * i;
    pixels[i] = ((raw[o + 3] << 24) | (raw[o] << 16) | (raw[o + 1] << 8) | raw[o + 2]) >>> 0;
  }
  return new RgbaImage(width, height, pixels);
}

test("true-scale exports match the recorded bytes and physical sizes", async () => {
  test.setTimeout(300_000);
  const record: Record<string, Record<string, string>> = {};
  for (const c of spec.cases) {
    const doc = decodeDocument(JSON.stringify(spec.documents[c.document]));
    const bytes = exportAll(doc, c.mmPerPx);
    if (c.physical !== null) assertPhysical(c.id, bytes, c.physical);
    else expect(dxfUnits(bytes.DXF), `${c.id} DXF units`).toBeNull();
    record[c.id] = Object.fromEntries(FORMATS.map((f) => [f, sha(bytes[f])]));
  }
  for (const t of spec.traced) {
    const fixture = fixtures.find((f) => f.id === t.fixture);
    expect(fixture, t.fixture).toBeDefined();
    const style = Styles.byId(fixture!.style)!;
    const subject = fixture!.subject === null ? null : Subjects.byId(fixture!.subject);
    const params = withOverrides(subject === null ? style.params : subject.adjust(style.params), fixture!.overrides);
    const result = await run(decodeInput(fixture!), params, undefined, undefined, false);
    expect(result.rectified, `${t.id} rectified`).toBe(false);
    const mm = workingScale(t.scale, [...t.steps, ...engineSteps(result.rectified)]);
    expect(mm, `${t.id} working scale`).toBe(t.mmPerPx);
    const bytes = exportAll(result.document, mm);
    if (t.physical !== null) assertPhysical(t.id, bytes, t.physical);
    else expect(svgSize(bytes.SVG)[0].endsWith("mm"), `${t.id} not to scale`).toBe(false);
  }
  if (WRITE_TO !== "") {
    mkdirSync(EXPECTED_DIR, { recursive: true });
    writeFileSync(
      EXPECTED_FILE,
      `${JSON.stringify({ format: "trace-conformance-exports-expected@1", sha256: record }, null, 2)}\n`
    );
    return;
  }
  const expected = JSON.parse(readFileSync(EXPECTED_FILE, "utf8")) as { sha256: Record<string, Record<string, string>> };
  expect(record).toEqual(expected.sha256);
});
