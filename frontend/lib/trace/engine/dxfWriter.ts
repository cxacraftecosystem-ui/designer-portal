import { DEFAULT_FLATTEN_TOLERANCE, VecDocument, VecLayer, VecPoint } from './path';
import { TRUE_SCALE_FLATTEN_MM, isScale } from './trueScale';

const INSUNITS_MILLIMETRES = '4';

function pair(out: string[], code: number, value: string): void {
  out.push(String(code));
  out.push(value);
}

function num(v: number): string {
  if (!Number.isFinite(v)) return '0.0';
  const s = v.toFixed(6);
  return s;
}

export function writeDxf(
  doc: VecDocument,
  flatten = DEFAULT_FLATTEN_TOLERANCE,
  mmPerPx: number | null = null,
): Uint8Array {
  const height = Math.max(1, doc.height);
  const mm = isScale(mmPerPx) ? mmPerPx : null;
  const regionFlatten = mm === null ? flatten : TRUE_SCALE_FLATTEN_MM / mm;
  const out: string[] = [];

  const layerNames: string[] = [];
  const shapeLayers: string[][] = [];
  for (let li = 0; li < doc.layers.length; li++) {
    const names = colourLayerNames(doc.layers[li], dxfName(doc.layers[li].name, li));
    shapeLayers.push(names);
    for (const name of names) if (!layerNames.includes(name)) layerNames.push(name);
  }

  pair(out, 0, 'SECTION');
  pair(out, 2, 'HEADER');
  pair(out, 9, '$ACADVER');
  pair(out, 1, 'AC1009');
  if (mm !== null) {
    pair(out, 9, '$INSUNITS');
    pair(out, 70, INSUNITS_MILLIMETRES);
  }
  pair(out, 9, '$INSBASE');
  pair(out, 10, '0.0');
  pair(out, 20, '0.0');
  pair(out, 30, '0.0');
  pair(out, 9, '$EXTMIN');
  pair(out, 10, '0.0');
  pair(out, 20, '0.0');
  pair(out, 30, '0.0');
  pair(out, 9, '$EXTMAX');
  pair(out, 10, num(mm === null ? doc.width : doc.width * mm));
  pair(out, 20, num(mm === null ? height : height * mm));
  pair(out, 30, '0.0');
  pair(out, 0, 'ENDSEC');

  pair(out, 0, 'SECTION');
  pair(out, 2, 'TABLES');
  pair(out, 0, 'TABLE');
  pair(out, 2, 'LTYPE');
  pair(out, 70, '1');
  pair(out, 0, 'LTYPE');
  pair(out, 2, 'CONTINUOUS');
  pair(out, 70, '0');
  pair(out, 3, 'Solid line');
  pair(out, 72, '65');
  pair(out, 73, '0');
  pair(out, 40, '0.0');
  pair(out, 0, 'ENDTAB');
  pair(out, 0, 'TABLE');
  pair(out, 2, 'LAYER');
  pair(out, 70, String(Math.max(1, layerNames.length)));
  if (layerNames.length === 0) {
    writeLayerRecord(out, '0');
  } else {
    for (const name of layerNames) writeLayerRecord(out, name);
  }
  pair(out, 0, 'ENDTAB');
  pair(out, 0, 'ENDSEC');

  pair(out, 0, 'SECTION');
  pair(out, 2, 'ENTITIES');
  for (let li = 0; li < doc.layers.length; li++) {
    const layer = doc.layers[li];
    if (!layer.visible) continue;
    const names = shapeLayers[li];
    for (let si = 0; si < layer.shapes.length; si++) {
      const shape = layer.shapes[si];
      const name = names[si];
      const pts = shape.path.flatten(shape.style.fill !== null ? regionFlatten : flatten);
      if (pts.length < 2) continue;
      writePolyline(out, name, pts, shape.path.closed, height, mm);
    }
  }
  pair(out, 0, 'ENDSEC');
  pair(out, 0, 'EOF');
  return new TextEncoder().encode(`${out.join('\r\n')}\r\n`);
}

function writeLayerRecord(out: string[], name: string): void {
  pair(out, 0, 'LAYER');
  pair(out, 2, name);
  pair(out, 70, '0');
  pair(out, 62, '7');
  pair(out, 6, 'CONTINUOUS');
}

function writePolyline(
  out: string[],
  layer: string,
  pts: readonly VecPoint[],
  closed: boolean,
  height: number,
  mm: number | null,
): void {
  pair(out, 0, 'POLYLINE');
  pair(out, 8, layer);
  pair(out, 66, '1');
  pair(out, 70, closed ? '1' : '0');
  pair(out, 10, '0.0');
  pair(out, 20, '0.0');
  pair(out, 30, '0.0');
  for (let i = 0; i < pts.length; i++) {
    pair(out, 0, 'VERTEX');
    pair(out, 8, layer);
    pair(out, 10, num(mm === null ? pts[i].x : pts[i].x * mm));
    pair(out, 20, num(mm === null ? height - pts[i].y : (height - pts[i].y) * mm));
    pair(out, 30, '0.0');
  }
  pair(out, 0, 'SEQEND');
  pair(out, 8, layer);
}

function hex6(argb: number): string {
  return (argb & 0xffffff).toString(16).toUpperCase().padStart(6, '0');
}

function colourLayerNames(layer: VecLayer, base: string): string[] {
  const fills: number[] = [];
  for (const shape of layer.shapes) {
    const fill = shape.style.fill;
    if (fill !== null && !fills.includes(fill)) fills.push(fill);
  }
  const split = fills.length > 1;
  const stem = base.slice(0, 24);
  return layer.shapes.map((shape) =>
    split && shape.style.fill !== null ? `${stem}_${hex6(shape.style.fill)}` : base,
  );
}

function dxfName(name: string, index: number): string {
  let out = '';
  const upper = name.toUpperCase();
  for (let i = 0; i < upper.length && out.length < 31; i++) {
    const c = upper[i];
    if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c === '$' || c === '-' || c === '_') {
      out += c;
    } else if (c === ' ') {
      out += '_';
    }
  }
  return out.length > 0 ? out : `LAYER${index}`;
}
