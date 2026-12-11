import { existsSync, readFileSync, readdirSync, statSync } from "node:fs";
import { basename, dirname, join, relative, resolve } from "node:path";

import { expect, test } from "@playwright/test";
import * as ts from "typescript";

const FRONTEND = resolve(__dirname, "..");
const RUNTIME = join(FRONTEND, "lib", "trace", "models", "runtime.ts");
const ORT = /^onnxruntime-web(\/|$)/;
const SOURCE = /\.(tsx?|mjs|js)$/;

const rel = (file: string) => relative(FRONTEND, file).split("\\").join("/");
const read = (file: string) => readFileSync(file, "utf8");

function walk(dir: string): string[] {
  if (!existsSync(dir)) return [];
  return readdirSync(dir).flatMap((name) => {
    const full = join(dir, name);
    if (name === "node_modules" || name.startsWith(".")) return [];
    return statSync(full).isDirectory() ? walk(full) : SOURCE.test(name) && !name.endsWith(".d.ts") ? [full] : [];
  });
}

function parse(file: string): ts.SourceFile {
  return ts.createSourceFile(file, read(file), ts.ScriptTarget.ES2022, true, file.endsWith("x") ? ts.ScriptKind.TSX : ts.ScriptKind.TS);
}

function resolveLocal(from: string, specifier: string): string | null {
  let base: string;
  if (specifier.startsWith("@/")) base = join(FRONTEND, specifier.slice(2));
  else if (specifier.startsWith(".")) base = resolve(dirname(from), specifier);
  else return null;
  for (const candidate of [base, `${base}.ts`, `${base}.tsx`, `${base}.js`, `${base}.mjs`, join(base, "index.ts"), join(base, "index.tsx")]) {
    if (existsSync(candidate) && statSync(candidate).isFile()) return candidate;
  }
  return null;
}

function typeOnly(statement: ts.ImportDeclaration | ts.ExportDeclaration): boolean {
  if (ts.isExportDeclaration(statement)) return statement.isTypeOnly;
  const clause = statement.importClause;
  if (!clause) return false;
  if (clause.isTypeOnly) return true;
  const bindings = clause.namedBindings;
  return !clause.name && !!bindings && ts.isNamedImports(bindings) && bindings.elements.length > 0 && bindings.elements.every((e) => e.isTypeOnly);
}

function staticSpecifiers(file: string): { specifier: string; typeOnly: boolean }[] {
  const out: { specifier: string; typeOnly: boolean }[] = [];
  for (const statement of parse(file).statements) {
    if ((ts.isImportDeclaration(statement) || ts.isExportDeclaration(statement)) && statement.moduleSpecifier && ts.isStringLiteral(statement.moduleSpecifier)) {
      out.push({ specifier: statement.moduleSpecifier.text, typeOnly: typeOnly(statement) });
    }
  }
  return out;
}

function dynamicSpecifiers(file: string): string[] {
  const out: string[] = [];
  const visit = (node: ts.Node) => {
    if (ts.isCallExpression(node) && node.expression.kind === ts.SyntaxKind.ImportKeyword && node.arguments.length > 0 && ts.isStringLiteralLike(node.arguments[0])) {
      out.push(node.arguments[0].text);
    }
    ts.forEachChild(node, visit);
  };
  visit(parse(file));
  return out;
}

function closure(roots: string[], followDynamic: boolean): Set<string> {
  const seen = new Set<string>();
  const queue = [...roots];
  while (queue.length > 0) {
    const file = queue.pop()!;
    if (seen.has(file)) continue;
    seen.add(file);
    const specifiers = staticSpecifiers(file)
      .filter(({ typeOnly: erased }) => !erased)
      .map(({ specifier }) => specifier)
      .concat(followDynamic ? dynamicSpecifiers(file) : []);
    for (const specifier of specifiers) {
      const target = resolveLocal(file, specifier);
      if (target && !seen.has(target)) queue.push(target);
    }
  }
  return seen;
}

type OrtUse = { file: string; kind: "static" | "dynamic" | "require" | "type"; specifier: string };

function ortUses(file: string): OrtUse[] {
  const uses: OrtUse[] = [];
  const visit = (node: ts.Node) => {
    if ((ts.isImportDeclaration(node) || ts.isExportDeclaration(node)) && node.moduleSpecifier && ts.isStringLiteral(node.moduleSpecifier) && ORT.test(node.moduleSpecifier.text)) {
      uses.push({ file: rel(file), kind: "static", specifier: node.moduleSpecifier.text });
    }
    if (ts.isCallExpression(node) && node.arguments.length > 0 && ts.isStringLiteralLike(node.arguments[0]) && ORT.test(node.arguments[0].text)) {
      if (node.expression.kind === ts.SyntaxKind.ImportKeyword) uses.push({ file: rel(file), kind: "dynamic", specifier: node.arguments[0].text });
      else if (ts.isIdentifier(node.expression) && node.expression.text === "require") uses.push({ file: rel(file), kind: "require", specifier: node.arguments[0].text });
    }
    if (ts.isImportTypeNode(node) && ts.isLiteralTypeNode(node.argument) && ts.isStringLiteral(node.argument.literal) && ORT.test(node.argument.literal.text)) {
      uses.push({ file: rel(file), kind: "type", specifier: node.argument.literal.text });
    }
    ts.forEachChild(node, visit);
  };
  visit(parse(file));
  return uses;
}

const appRoots = walk(join(FRONTEND, "app"));
const pageClosure = closure(appRoots, false);
const mainThreadClosure = closure(appRoots, true);
const allSources = ["app", "components", "lib"].flatMap((dir) => walk(join(FRONTEND, dir))).concat([join(FRONTEND, "proxy.ts")].filter(existsSync));

test("the page bundle's static import closure never reaches onnxruntime-web or the model runtime", () => {
  expect(pageClosure.size).toBeGreaterThan(50);
  const offenders = [...pageClosure].flatMap((file) =>
    staticSpecifiers(file)
      .filter(({ specifier }) => ORT.test(specifier))
      .map(({ specifier }) => `${rel(file)} → ${specifier}`)
  );
  expect(offenders, "a module on the page bundle imports onnxruntime-web statically").toEqual([]);
  expect([...pageClosure].map(rel), "the model runtime is on the page bundle").not.toContain(rel(RUNTIME));
});

test("nothing the main thread can load, even through its lazy chunks, reaches onnxruntime-web", () => {
  const names = [...mainThreadClosure].map((file) => basename(file));
  expect(names, "the import walk never reached the trace runtime door").toContain("traceRuntime.ts");
  const offenders = [...mainThreadClosure].flatMap((file) =>
    [...staticSpecifiers(file).map(({ specifier }) => specifier), ...dynamicSpecifiers(file)]
      .filter((specifier) => ORT.test(specifier))
      .map((specifier) => `${rel(file)} → ${specifier}`)
  );
  expect(offenders, "a main-thread chunk loads onnxruntime-web").toEqual([]);
  expect([...mainThreadClosure].map(rel), "the model runtime is reachable from the page").not.toContain(rel(RUNTIME));
});

test("onnxruntime-web reaches no bundle: the runtime names it only as a type and imports it from the self-hosted copy", () => {
  const uses = allSources.flatMap(ortUses);
  const outside = uses.filter((use) => use.file !== rel(RUNTIME));
  expect(outside, "onnxruntime-web is referenced outside lib/trace/models/runtime.ts").toEqual([]);
  expect(uses.filter((use) => use.kind === "static" || use.kind === "require"), "onnxruntime-web is loaded eagerly").toEqual([]);
  expect(uses.filter((use) => use.kind === "dynamic"), "onnxruntime-web is bundled, which emits its WASM into .next/static/media").toEqual([]);
  expect(uses.filter((use) => use.kind === "type").map((use) => use.specifier)).toEqual(["onnxruntime-web/wasm"]);
  const runtime = read(RUNTIME);
  expect(runtime).toContain("import(/* webpackIgnore: true */ /* turbopackIgnore: true */ url)");
  expect(runtime).toContain("${ORT_WASM_BASE}${ORT_RUNTIME_MODULES[backend]}");
});

test("only worker code may import the model runtime, and nothing does from the page", () => {
  const importers = allSources.filter((file) =>
    staticSpecifiers(file).some(({ specifier, typeOnly: erased }) => !erased && resolveLocal(file, specifier) === RUNTIME)
  );
  const allowed = importers.filter((file) => /[\\/]worker[\\/]|\.worker\.ts$|[\\/]lib[\\/]trace[\\/]models[\\/]/.test(file));
  expect(importers.map(rel), "a non-worker module imports the model runtime").toEqual(allowed.map(rel));
  for (const file of importers) expect(mainThreadClosure.has(file), `${rel(file)} is reachable from the page`).toBe(false);
});

test("the model runtime refuses to run outside a worker and sets the self-hosted WASM path", () => {
  const source = read(RUNTIME);
  expect(source).toContain("if (!insideWorker()) throw");
  expect(source).toContain("runtime.env.wasm.wasmPaths = ORT_WASM_BASE;");
  expect(source).toContain('graphOptimizationLevel: "basic"');
});
