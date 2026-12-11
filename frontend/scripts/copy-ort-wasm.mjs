import { copyFileSync, existsSync, mkdirSync, readFileSync, statSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const FILES = [
  "ort-wasm-simd-threaded.mjs",
  "ort-wasm-simd-threaded.wasm",
  "ort-wasm-simd-threaded.asyncify.mjs",
  "ort-wasm-simd-threaded.asyncify.wasm"
];

const frontend = join(dirname(fileURLToPath(import.meta.url)), "..");
const packageDir = join(frontend, "node_modules", "onnxruntime-web");
const pinned = JSON.parse(readFileSync(join(frontend, "package.json"), "utf8")).dependencies["onnxruntime-web"];
const installed = JSON.parse(readFileSync(join(packageDir, "package.json"), "utf8")).version;

if (installed !== pinned) {
  console.error(`onnxruntime-web ${installed} is installed, package.json pins ${pinned}`);
  process.exit(1);
}

const target = join(frontend, "public", "ort", installed);
mkdirSync(target, { recursive: true });
for (const name of FILES) {
  const from = join(packageDir, "dist", name);
  const to = join(target, name);
  if (existsSync(to) && statSync(to).size === statSync(from).size) continue;
  copyFileSync(from, to);
}
console.log(`onnxruntime-web ${installed}: ${FILES.length} runtime files in public/ort/${installed}/`);
