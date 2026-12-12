import { RESOURCES } from './spec.generated';

export function decodeRefusal(width: number, height: number): string | null {
  const d = RESOURCES.decode;
  if (width * height <= d.maxSourcePixels && Math.max(width, height) <= d.maxSourceEdge) return null;
  return d.tooLarge
    .replace('{width}', String(width))
    .replace('{height}', String(height))
    .replace('{edge}', String(d.suggestedLongEdge));
}

export function unreadableSizeSentence(): string {
  return RESOURCES.decode.unreadable;
}
