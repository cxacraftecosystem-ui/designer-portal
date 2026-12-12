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

function checkPdf(where: string, bytes: Uint8Array): void {
  const pdf = Buffer.from(bytes).toString("latin1");
  expect(pdf.startsWith("%PDF-1.4\n"), where).toBe(true);
  const tail = /startxref\n(\d+)\n%%EOF\n$/.exec(pdf);
  expect(tail, `${where} startxref`).not.toBeNull();
  const xref = Number(tail![1]);
  const head = /^xref\n0 (\d+)\n/.exec(pdf.slice(xref));
  expect(head, `${where} xref at startxref`).not.toBeNull();
  const count = Number(head![1]);
  const table = xref + head![0].length;
  expect(pdf.slice(table, table + 20), where).toBe("0000000000 65535 f \n");
  for (let n = 1; n < count; n++) {
    const entry = pdf.slice(table + 20 * n, table + 20 * n + 20);
    expect(entry, `${where} entry ${n}`).toMatch(/^\d{10} 00000 n \n$/);
    expect(pdf.startsWith(`${n} 0 obj\n`, Number(entry.slice(0, 10))), `${where} object ${n}`).toBe(true);
  }
  expect(pdf.startsWith(`trailer\n<< /Size ${count} /Root 1 0 R`, table + 20 * count), where).toBe(true);
  const stream = /<< \/Length (\d+) >>\nstream\n/.exec(pdf);
  expect(stream, where).not.toBeNull();
  expect(pdf.startsWith("\nendstream", stream!.index + stream![0].length + Number(stream![1])), `${where} Length`).toBe(true);
  for (const m of pdf.matchAll(/(\S+) (\S+) (\S+) (rg|RG)\n/g)) {
    for (const v of [m[1], m[2], m[3]]) expect(Number(v) >= 0 && Number(v) <= 1, `${where} ${m[0]}`).toBe(true);
  }
}

function checkEps(where: string, bytes: Uint8Array): void {
  expect(bytes.every((b) => b < 128), `${where} seven-bit`).toBe(true);
  const lines = text(bytes).replace(/\n$/, "").split("\n");
  expect(lines[0], where).toBe("%!PS-Adobe-3.0 EPSF-3.0");
  const end = lines.indexOf("%%EndComments");
  expect(end, where).toBeGreaterThan(0);
  const header = lines.slice(1, end);
  for (const line of header) expect(line.startsWith("%%"), `${where} ${line}`).toBe(true);
  for (const key of ["%%BoundingBox: ", "%%HiResBoundingBox: ", "%%LanguageLevel: ", "%%Pages: 1"]) {
    expect(header.filter((l) => l.startsWith(key)).length, `${where} ${key}`).toBe(1);
  }
  expect(lines.indexOf("%%EndProlog"), where).toBeGreaterThan(lines.indexOf("%%BeginProlog"));
  expect(lines.indexOf("%%Page: 1 1"), where).toBeGreaterThan(lines.indexOf("%%EndProlog"));
  expect(lines[lines.length - 1], where).toBe("%%EOF");
  expect(lines.filter((l) => l === "gsave").length, where).toBe(lines.filter((l) => l === "grestore").length);
  const box = header.find((l) => l.startsWith("%%BoundingBox: "))!.split(" ").slice(1);
  const hi = header.find((l) => l.startsWith("%%HiResBoundingBox: "))!.split(" ").slice(1);
  for (const v of box) expect(v, `${where} integer box`).toMatch(/^-?\d+$/);
  expect(box.slice(0, 2), where).toEqual(["0", "0"]);
  expect(box.slice(2).map(Number), where).toEqual(hi.slice(2).map((v) => Math.ceil(Number(v))));
  const concat = lines.filter((l) => l.endsWith(" concat"));
  expect(concat.length, where).toBe(1);
  expect(concat[0], where).toMatch(/^\[\S+ 0 0 \S+ 0 \S+\] concat$/);
  for (const m of text(bytes).matchAll(/(\S+) (\S+) (\S+) setrgbcolor/g)) {
    for (const v of [m[1], m[2], m[3]]) expect(Number(v) >= 0 && Number(v) <= 1, `${where} ${m[0]}`).toBe(true);
  }
}

function checkDxf(where: string, bytes: Uint8Array): void {
  const raw = text(bytes);
  expect(raw.endsWith("\r\n"), where).toBe(true);
  const lines = raw.slice(0, -2).split("\r\n");
  expect(lines.length % 2, `${where} pairs`).toBe(0);
  const pairs: [number, string][] = [];
  for (let i = 0; i < lines.length; i += 2) {
    expect(lines[i], `${where} group code`).toMatch(/^\d{1,4}$/);
    pairs.push([Number(lines[i]), lines[i + 1]]);
  }
  expect(pairs[pairs.length - 1], where).toEqual([0, "EOF"]);
  const sections: string[] = [];
  const defined = new Set<string>();
  const used = new Set<string>();
  let open: string | null = null;
  let table: string | null = null;
  let polyline = false;
  let record = "";
  for (let i = 0; i < pairs.length; i++) {
    const [code, value] = pairs[i];
    if (code !== 0) {
      if (record === "LAYER" && code === 6) used.add(value);
      continue;
    }
    record = value;
    if (value === "SECTION") {
      expect(open, `${where} nested section`).toBeNull();
      expect(pairs[i + 1][0], where).toBe(2);
      open = pairs[i + 1][1];
      sections.push(open);
    } else if (value === "ENDSEC") {
      expect(open !== null && table === null && !polyline, `${where} ENDSEC`).toBe(true);
      open = null;
    } else if (value === "TABLE") {
      expect(open, where).toBe("TABLES");
      table = pairs[i + 1][1];
    } else if (value === "ENDTAB") {
      table = null;
    } else if (value === "LTYPE" && table === "LTYPE") {
      defined.add(pairs[i + 1][1]);
    } else if (value === "POLYLINE") {
      polyline = true;
    } else if (value === "VERTEX") {
      expect(polyline, `${where} stray VERTEX`).toBe(true);
    } else if (value === "SEQEND") {
      polyline = false;
    }
  }
  expect(open, where).toBeNull();
  expect(sections, where).toEqual(["HEADER", "TABLES", "ENTITIES"]);
  expect(used.size, where).toBeGreaterThan(0);
  for (const name of used) expect(defined.has(name), `${where} linetype ${name}`).toBe(true);
}

test("every PDF, EPS and DXF export is well formed", () => {
  for (const c of spec.cases) {
    const bytes = exportAll(decodeDocument(JSON.stringify(spec.documents[c.document])), c.mmPerPx);
    checkPdf(`${c.id} PDF`, bytes.PDF);
    checkEps(`${c.id} EPS`, bytes.EPS);
    checkDxf(`${c.id} DXF`, bytes.DXF);
  }
  const lineArt = exportAll(decodeDocument(JSON.stringify(spec.documents["line-art"])), null);
  expect(text(lineArt.PDF)).toContain("\n0 0 0 RG\n");
  expect(text(lineArt.EPS)).toContain("\n[1 0 0 -1 0 150] concat\n");
});
