import { expect, test } from "@playwright/test";
import { readFileSync } from "node:fs";
import path from "node:path";
import { inflateSync } from "node:zlib";
import { RgbaImage } from "@/lib/trace/engine/buffers";
import * as ColourRegions from "@/lib/trace/engine/colourRegions";
import { withOverrides, type TraceParamsInput } from "@/lib/trace/engine/params";
import { run } from "@/lib/trace/engine/pipeline";
import { ColourCount, VectorModeParam } from "@/lib/trace/engine/spec.generated";
import * as Styles from "@/lib/trace/engine/styles";
import { write as writeSvg } from "@/lib/trace/engine/svgWriter";
import { writeDxf } from "@/lib/trace/engine/dxfWriter";
import { Xorshift32 } from "@/lib/trace/engine/random";

const CONFORMANCE = path.resolve(process.cwd(), "..", "trace-engine", "conformance");

interface Fixture {
  readonly id: string;
  readonly input: string;
  readonly style: string;
  readonly overrides: TraceParamsInput & { output?: { vectorMode?: string } };
}

const fixtures = (JSON.parse(readFileSync(path.join(CONFORMANCE, "fixtures.json"), "utf8")) as { fixtures: Fixture[] }).fixtures.filter(
  (f) => f.overrides.output?.vectorMode === VectorModeParam.COLOUR_REGIONS,
);

function readImage(file: string): RgbaImage {
  const raw = inflateSync(readFileSync(file));
  expect(raw.subarray(0, 4).toString("latin1")).toBe("TRC1");
  const width = raw.readUInt32LE(4);
  const height = raw.readUInt32LE(8);
  const payload = raw.subarray(12);
  const pixels = new Uint32Array(width * height);
  for (let i = 0; i < pixels.length; i++) {
    const o = 4 * i;
    pixels[i] = ((payload[o + 3] << 24) | (payload[o] << 16) | (payload[o + 1] << 8) | payload[o + 2]) >>> 0;
  }
  return new RgbaImage(width, height, pixels);
}

function invariantProblems(result: ColourRegions.ColourRegionsResult): string[] {
  const problems: string[] = [];
  const { width: w, height: h, edges, regions } = result;
  const refs = new Map<number, { forward: number; backward: number }>();
  for (const region of regions) {
    for (const ring of region.rings) {
      for (const ref of ring) {
        const e = edges[ref.edge];
        const side = ref.reversed ? e.right : e.left;
        if (side !== region.id) problems.push(`region ${region.id} references edge ${ref.edge} from the wrong side`);
        const entry = refs.get(ref.edge) ?? { forward: 0, backward: 0 };
        if (ref.reversed) entry.backward++;
        else entry.forward++;
        refs.set(ref.edge, entry);
      }
      const path = ColourRegions.ringPathOf(ring, edges);
      const last = path.segments[path.segments.length - 1].to;
      if (last.x !== path.start.x || last.y !== path.start.y) problems.push(`a ring of region ${region.id} does not close`);
    }
  }
  for (let e = 0; e < edges.length; e++) {
    const entry = refs.get(e) ?? { forward: 0, backward: 0 };
    const internal = edges[e].left >= 0 && edges[e].right >= 0;
    if (internal && (entry.forward !== 1 || entry.backward !== 1)) {
      problems.push(`internal edge ${e} is referenced ${entry.forward} times forward and ${entry.backward} times reversed`);
    }
    if (!internal && entry.forward + entry.backward !== 1) problems.push(`border edge ${e} is referenced ${entry.forward + entry.backward} times`);
  }
  const cover = new Int32Array(w * h).fill(-1);
  const hits = new Uint8Array(w * h);
  for (const region of regions) {
    const crossings: number[][] = [];
    for (let y = 0; y < h; y++) crossings.push([]);
    let area2 = 0;
    for (const ring of region.rings) {
      for (const ref of ring) {
        const c = edges[ref.edge].corners;
        area2 += ref.reversed ? -edges[ref.edge].area2 : edges[ref.edge].area2;
        for (let i = 0; i + 3 < c.length; i += 2) {
          if (c[i] !== c[i + 2]) continue;
          const y0 = Math.min(c[i + 1], c[i + 3]);
          crossings[y0].push(c[i]);
        }
      }
    }
    if (-area2 / 2 !== region.area) problems.push(`region ${region.id} encloses ${-area2 / 2} px by its rings but holds ${region.area}`);
    for (let y = 0; y < h; y++) {
      const xs = crossings[y].sort((a, b) => a - b);
      for (let k = 0; k + 1 < xs.length; k += 2) {
        for (let x = xs[k]; x < xs[k + 1]; x++) {
          hits[y * w + x]++;
          cover[y * w + x] = region.id;
        }
      }
    }
  }
  let wrong = 0;
  for (let p = 0; p < w * h; p++) if (hits[p] !== 1 || cover[p] !== result.regionOf[p]) wrong++;
  if (wrong > 0) problems.push(`${wrong} pixels are not covered by exactly their own region`);
  return problems;
}

test.describe("colour regions", () => {
  test("the conformance list holds the three colour fixtures", () => {
    expect(fixtures.map((f) => f.id)).toEqual(["colour-hole", "colour-junction", "colour-photo"]);
  });

  for (const fixture of fixtures) {
    test(`shared borders on ${fixture.id}: every internal edge twice with opposite orientation, the regions tile the image`, () => {
      const image = readImage(path.join(CONFORMANCE, fixture.input));
      const params = withOverrides(Styles.byId(fixture.style)!.params, fixture.overrides);
      const result = ColourRegions.trace(
        image,
        {
          colourCount: params.output.colourCount,
          simplify: params.output.simplify,
          fitError: params.output.fitError,
          corner: params.output.corner,
          smoothIterations: params.output.smoothIterations,
        },
        Math.max(image.width, image.height),
      );
      expect(invariantProblems(result)).toEqual([]);
      expect(result.regions.length).toBeGreaterThan(1);
      const internal = result.edges.filter((e) => e.left >= 0 && e.right >= 0).length;
      expect(internal).toBeGreaterThan(0);
    });
  }

  test("the hole fixture gives the ring a hole and the junction fixture a vertex where three regions meet", () => {
    const params = (f: Fixture) => withOverrides(Styles.byId(f.style)!.params, f.overrides).output;
    const hole = fixtures.find((f) => f.id === "colour-hole")!;
    const holeImage = readImage(path.join(CONFORMANCE, hole.input));
    const holed = ColourRegions.trace(holeImage, params(hole), Math.max(holeImage.width, holeImage.height));
    expect(holed.regions.some((r) => r.rings.length > 1)).toBe(true);
    const junction = fixtures.find((f) => f.id === "colour-junction")!;
    const junctionImage = readImage(path.join(CONFORMANCE, junction.input));
    const met = ColourRegions.trace(junctionImage, params(junction), Math.max(junctionImage.width, junctionImage.height));
    const { width: w, height: h, vertices } = met;
    let interior = 0;
    for (let v = 0; v < vertices.length; v += 2) {
      const x = vertices[v];
      const y = vertices[v + 1];
      if (x > 0 && y > 0 && x < w && y < h) interior++;
    }
    expect(interior).toBeGreaterThan(0);
  });

  test("the SVG holds one even-odd path per region, largest first, and the DXF one layer per colour", async () => {
    const hole = fixtures.find((f) => f.id === "colour-hole")!;
    const image = readImage(path.join(CONFORMANCE, hole.input));
    const params = withOverrides(Styles.byId(hole.style)!.params, hole.overrides);
    const result = await run(image, params, undefined, undefined, false);
    const shapes = result.document.layers[0].shapes;
    const ids = new Set(shapes.map((s) => s.path.id));
    const svg = writeSvg(result.document);
    const paths = svg.match(/<path [^>]*>/g) ?? [];
    expect(paths.length).toBe(ids.size);
    for (const p of paths) {
      expect(p).toMatch(/fill="#[0-9a-f]{6}" fill-rule="evenodd"/);
      expect(p).not.toContain("stroke=");
    }
    const fills = new Set(shapes.map((s) => s.style.fill));
    const dxf = new TextDecoder().decode(writeDxf(result.document));
    const layers = new Set((dxf.match(/\r\n8\r\n[^\r]+/g) ?? []).map((m) => m.split("\r\n")[2]));
    expect(layers.size).toBe(fills.size);
    expect(result.notes.some((n) => n.startsWith("Colour regions: "))).toBe(true);
  });

  test("a manual colour count caps the palette and CIEDE2000 matches the published pairs", () => {
    const params = { colourCount: ColourCount.K2, simplify: 1, fitError: 1.6, corner: 100, smoothIterations: 1 };
    const fixture = fixtures.find((f) => f.id === "colour-photo")!;
    const image = readImage(path.join(CONFORMANCE, fixture.input));
    expect(ColourRegions.trace(image, params, Math.max(image.width, image.height)).palette.length).toBe(2);
    expect(ColourRegions.deltaE00(50, 2.6772, -79.7751, 50, 0, -82.7485)).toBeCloseTo(2.0425, 4);
    expect(ColourRegions.deltaE00(50, 2.5, 0, 73, 25, -18)).toBeCloseTo(27.1492, 4);
    expect(ColourRegions.deltaE00(2.0776, 0.0795, -1.135, 0.9033, -0.0636, -0.5514)).toBeCloseTo(0.9082, 4);
  });

  test("the shared generator is xorshift32 from the spec's seed", () => {
    const rng = new Xorshift32(0x9e3779b9);
    const first = [rng.nextUint(), rng.nextUint(), rng.nextUint()];
    expect(first).toEqual([1359758873, 3761132862, 2075758394]);
  });
});
