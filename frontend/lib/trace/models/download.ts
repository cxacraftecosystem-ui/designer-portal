import type { ImageModelEntry } from "@/lib/trace/models/catalogue";

export interface ModelStore {
  size(name: string): Promise<number>;
  read(name: string): Promise<Uint8Array | null>;
  append(name: string, chunk: Uint8Array): Promise<void>;
  remove(name: string): Promise<void>;
  commit(from: string, to: string): Promise<void>;
}

export type ModelDownloadFailure = "HTTP" | "SHORT" | "TOO_LONG" | "DIGEST";

export class ModelDownloadError extends Error {
  constructor(
    readonly reason: ModelDownloadFailure,
    message: string,
    readonly status?: number
  ) {
    super(message);
    this.name = "ModelDownloadError";
  }
}

export type ModelDownloadProgress = { received: number; total: number; resumedFrom: number };

export type ModelDownloadOptions = {
  entry: ImageModelEntry;
  url: string;
  store: ModelStore;
  fetch?: (input: string, init?: RequestInit) => Promise<Response>;
  init?: RequestInit;
  signal?: AbortSignal;
  onProgress?: (progress: ModelDownloadProgress) => void;
  flushBytes?: number;
};

const DEFAULT_FLUSH_BYTES = 4 * 1024 * 1024;
const MAX_ATTEMPTS = 2;

export function completeName(entry: ImageModelEntry): string {
  return `${entry.artifactId}__${entry.fileName}`;
}

export function partialName(entry: ImageModelEntry): string {
  return `${completeName(entry)}.part`;
}

export function parseContentRangeStart(header: string | null): number | null {
  const match = /^bytes (\d+)-(\d+)\/(\d+|\*)$/.exec((header ?? "").trim());
  if (!match) return null;
  const start = Number(match[1]);
  const end = Number(match[2]);
  return Number.isSafeInteger(start) && Number.isSafeInteger(end) && end >= start ? start : null;
}

export async function sha256Hex(bytes: Uint8Array): Promise<string> {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes as Uint8Array<ArrayBuffer>));
  return Array.from(digest, (b) => b.toString(16).padStart(2, "0")).join("");
}

function concat(parts: Uint8Array[], total: number): Uint8Array {
  const out = new Uint8Array(total);
  let offset = 0;
  for (const part of parts) {
    out.set(part, offset);
    offset += part.byteLength;
  }
  return out;
}

async function discard(response: Response): Promise<void> {
  try {
    await response.body?.cancel();
  } catch {
    return;
  }
}

async function streamInto(
  response: Response,
  store: ModelStore,
  name: string,
  from: number,
  options: ModelDownloadOptions
): Promise<number> {
  const total = options.entry.bytes;
  const flushBytes = options.flushBytes ?? DEFAULT_FLUSH_BYTES;
  let size = from;
  let pending: Uint8Array[] = [];
  let pendingBytes = 0;
  const flush = async () => {
    if (pendingBytes === 0) return;
    const chunk = concat(pending, pendingBytes);
    pending = [];
    pendingBytes = 0;
    await store.append(name, chunk);
    size += chunk.byteLength;
  };
  if (!response.body) {
    const whole = new Uint8Array(await response.arrayBuffer());
    await store.append(name, whole);
    return from + whole.byteLength;
  }
  const reader = response.body.getReader();
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      pending.push(value);
      pendingBytes += value.byteLength;
      options.onProgress?.({ received: size + pendingBytes, total, resumedFrom: from });
      if (size + pendingBytes > total) {
        await reader.cancel();
        break;
      }
      if (pendingBytes >= flushBytes) await flush();
    }
  } finally {
    await flush();
  }
  return size;
}

export async function downloadImageModel(options: ModelDownloadOptions): Promise<Uint8Array> {
  const { entry, url, store } = options;
  const doFetch = options.fetch ?? ((input: string, init?: RequestInit) => fetch(input, init));
  const complete = completeName(entry);
  const partial = partialName(entry);

  const ready = await store.read(complete);
  if (ready) {
    if (ready.byteLength === entry.bytes && (await sha256Hex(ready)) === entry.sha256) return ready;
    await store.remove(complete);
  }

  let have = await store.size(partial);
  if (have > entry.bytes) {
    await store.remove(partial);
    have = 0;
  }

  for (let attempt = 0; attempt < MAX_ATTEMPTS && have < entry.bytes; attempt += 1) {
    const headers = new Headers(options.init?.headers);
    if (have > 0) headers.set("Range", `bytes=${have}-`);
    else headers.delete("Range");
    const response = await doFetch(url, { ...options.init, headers, signal: options.signal });
    if (response.status === 206) {
      if (parseContentRangeStart(response.headers.get("Content-Range")) !== have) {
        await discard(response);
        await store.remove(partial);
        have = 0;
        continue;
      }
    } else if (response.status === 200) {
      if (have > 0) {
        await store.remove(partial);
        have = 0;
      }
    } else if (response.status === 416 && have > 0) {
      await discard(response);
      await store.remove(partial);
      have = 0;
      continue;
    } else {
      await discard(response);
      throw new ModelDownloadError("HTTP", `${entry.artifactId}: the model route answered ${response.status}`, response.status);
    }
    have = await streamInto(response, store, partial, have, options);
    break;
  }

  if (have > entry.bytes) {
    await store.remove(partial);
    throw new ModelDownloadError("TOO_LONG", `${entry.artifactId}: received more than ${entry.bytes} bytes`);
  }
  if (have < entry.bytes) {
    throw new ModelDownloadError("SHORT", `${entry.artifactId}: ${have} of ${entry.bytes} bytes; the rest resumes from here`);
  }

  const bytes = await store.read(partial);
  if (!bytes || bytes.byteLength !== entry.bytes || (await sha256Hex(bytes)) !== entry.sha256) {
    await store.remove(partial);
    throw new ModelDownloadError("DIGEST", `${entry.artifactId}: the downloaded bytes do not match the pinned SHA-256`);
  }
  await store.commit(partial, complete);
  return bytes;
}

export function memoryModelStore(): ModelStore {
  const files = new Map<string, Uint8Array[]>();
  const bytesOf = (name: string) => (files.get(name) ?? []).reduce((sum, part) => sum + part.byteLength, 0);
  return {
    async size(name) {
      return bytesOf(name);
    },
    async read(name) {
      const parts = files.get(name);
      return parts ? concat(parts, bytesOf(name)) : null;
    },
    async append(name, chunk) {
      files.set(name, [...(files.get(name) ?? []), chunk.slice()]);
    },
    async remove(name) {
      files.delete(name);
    },
    async commit(from, to) {
      const parts = files.get(from);
      if (!parts) return;
      files.set(to, parts);
      files.delete(from);
    }
  };
}

type MovableHandle = FileSystemFileHandle & { move?: (name: string) => Promise<void> };

function isNotFound(error: unknown): boolean {
  return error instanceof DOMException && (error.name === "NotFoundError" || error.name === "TypeMismatchError");
}

export function opfsModelStore(root: () => Promise<FileSystemDirectoryHandle>, folder = "trace-models"): ModelStore {
  const dir = async () => (await root()).getDirectoryHandle(folder, { create: true });
  const fileOf = async (name: string): Promise<File | null> => {
    try {
      return await (await (await dir()).getFileHandle(name)).getFile();
    } catch (error) {
      if (isNotFound(error)) return null;
      throw error;
    }
  };
  const remove = async (name: string) => {
    try {
      await (await dir()).removeEntry(name);
    } catch (error) {
      if (!isNotFound(error)) throw error;
    }
  };
  const write = async (name: string, chunk: Uint8Array, keep: boolean) => {
    const handle = await (await dir()).getFileHandle(name, { create: true });
    const existing = keep ? (await handle.getFile()).size : 0;
    const writable = await handle.createWritable({ keepExistingData: keep });
    await writable.seek(existing);
    await writable.write(chunk as Uint8Array<ArrayBuffer>);
    await writable.close();
  };
  return {
    async size(name) {
      return (await fileOf(name))?.size ?? 0;
    },
    async read(name) {
      const file = await fileOf(name);
      return file ? new Uint8Array(await file.arrayBuffer()) : null;
    },
    async append(name, chunk) {
      await write(name, chunk, true);
    },
    remove,
    async commit(from, to) {
      await remove(to);
      const handle = (await (await dir()).getFileHandle(from)) as MovableHandle;
      if (typeof handle.move === "function") {
        await handle.move(to);
        return;
      }
      const file = await handle.getFile();
      await write(to, new Uint8Array(await file.arrayBuffer()), false);
      await remove(from);
    }
  };
}

export function defaultModelStore(): ModelStore {
  const storage = (globalThis.navigator as Navigator | undefined)?.storage;
  if (storage && typeof storage.getDirectory === "function") return opfsModelStore(() => storage.getDirectory());
  return memoryModelStore();
}
