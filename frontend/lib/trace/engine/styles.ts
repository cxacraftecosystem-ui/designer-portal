import { Limits, TraceParams, defaultTraceParams, expandLeaves, withOverrides } from './params';
import { STYLE_SPECS } from './spec.generated';

export interface StylePreset {
  readonly id: string;
  readonly name: string;
  readonly description: string;
  readonly group: string;
  readonly params: TraceParams;
}

export const ALL: readonly StylePreset[] = STYLE_SPECS.map((spec) => ({
  id: spec.id,
  name: spec.name,
  description: spec.description,
  group: spec.group,
  params: withOverrides(defaultTraceParams(), { ...expandLeaves(spec.overrides), styleId: spec.id }),
}));

const BY_ID = new Map<string, StylePreset>(ALL.map((s) => [s.id, s]));

export function byId(id: string): StylePreset | null {
  return BY_ID.get(id) ?? null;
}

export function defaultPreset(): StylePreset {
  return byId(Limits.DEFAULT_STYLE_ID) ?? ALL[0];
}

export function groups(): string[] {
  const seen: string[] = [];
  for (const s of ALL) if (!seen.includes(s.group)) seen.push(s.group);
  return seen;
}

export function inGroup(group: string): StylePreset[] {
  return ALL.filter((s) => s.group === group);
}
