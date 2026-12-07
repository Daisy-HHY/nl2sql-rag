#!/usr/bin/env node
/**
 * repo-guard.mjs — Executable static lint & invariant gate for NL2SQL-RAG.
 * Replaces unstructured prose reminders in AGENTS.md / skills / docs with deterministic checks.
 *
 * Usage:
 *   node scripts/repo-guard.mjs [--json] [--ci]
 */

import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = dirname(__filename);
const ROOT = resolve(__dirname, '..');

const args = new Set(process.argv.slice(2));
const asJson = args.has('--json');
const runCi = args.has('--ci');

function walkFiles(dir, extensions, out = []) {
  if (!existsSync(dir)) return out;
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      if (['node_modules', 'target', 'dist', '.git'].includes(entry.name)) continue;
      walkFiles(full, extensions, out);
    } else if (extensions.some((ext) => entry.name.endsWith(ext))) {
      out.push(full);
    }
  }
  return out;
}

function runCmd(command, cmdArgs, cwd = ROOT) {
  const isWin = process.platform === 'win32';
  const res = spawnSync(command, cmdArgs, {
    cwd,
    encoding: 'utf8',
    shell: isWin && (command.endsWith('.cmd') || command === 'mvn' || command === 'npm'),
  });
  return {
    status: res.status ?? 1,
    stdout: (res.stdout || '').trim(),
    stderr: (res.stderr || '').trim(),
  };
}

const checks = [];

// 1. Java compiler hard constraints (Java 21 + -Xlint:all + -Werror)
{
  const pomPath = join(ROOT, 'backend', 'pom.xml');
  const pom = existsSync(pomPath) ? readFileSync(pomPath, 'utf8') : '';
  const ok =
    pom.includes('<java.version>21</java.version>') &&
    pom.includes('<release>21</release>') &&
    pom.includes('<arg>-Xlint:all</arg>') &&
    pom.includes('<arg>-Werror</arg>');
  checks.push({
    name: 'maven-java21-werror',
    ok,
    detail: ok
      ? 'backend/pom.xml enforces Java 21 + -Xlint:all -Werror'
      : 'backend/pom.xml missing Java 21 or -Xlint:all -Werror compiler flags',
  });
}

// 2. Ban @SuppressWarnings escape hatches in backend main Java sources
{
  const javaFiles = walkFiles(join(ROOT, 'backend', 'src', 'main', 'java'), ['.java']);
  const violations = [];
  for (const file of javaFiles) {
    const lines = readFileSync(file, 'utf8').split(/\r?\n/);
    lines.forEach((line, idx) => {
      if (/@SuppressWarnings\b/.test(line)) {
        violations.push(`${relative(ROOT, file)}:${idx + 1}`);
      }
    });
  }
  checks.push({
    name: 'java-no-suppress-warnings',
    ok: violations.length === 0,
    detail:
      violations.length === 0
        ? `Scanned ${javaFiles.length} Java main files; 0 @SuppressWarnings found`
        : `Forbidden @SuppressWarnings in: ${violations.join(', ')}`,
  });
}

// 3. TypeScript strict mode & ban @ts-ignore/@ts-nocheck/@ts-expect-error/eval/new Function
{
  const tsconfigPath = join(ROOT, 'frontend', 'tsconfig.json');
  const tsconfig = existsSync(tsconfigPath) ? JSON.parse(readFileSync(tsconfigPath, 'utf8')) : {};
  const co = tsconfig.compilerOptions || {};
  const strictOk = co.strict === true && co.noUnusedLocals === true && co.noUnusedParameters === true;

  const feFiles = walkFiles(join(ROOT, 'frontend', 'src'), ['.ts', '.vue']);
  const violations = [];
  const forbiddenRe = /@ts-ignore|@ts-nocheck|@ts-expect-error|\beval\s*\(|new\s+Function\s*\(/;
  for (const file of feFiles) {
    const lines = readFileSync(file, 'utf8').split(/\r?\n/);
    lines.forEach((line, idx) => {
      if (forbiddenRe.test(line)) {
        violations.push(`${relative(ROOT, file)}:${idx + 1}`);
      }
    });
  }
  const ok = strictOk && violations.length === 0;
  checks.push({
    name: 'frontend-strict-and-safe',
    ok,
    detail: ok
      ? `tsconfig strict flags active; scanned ${feFiles.length} TS/Vue files with 0 suppressions or dynamic eval`
      : `strictOk=${strictOk}; violations=${violations.join(', ') || 'none'}`,
  });
}

// 4. Official thesis templates read-only protection (enforced whenever 模板/ is present)
{
  const templateDir = join(ROOT, '模板');
  if (!existsSync(templateDir)) {
    checks.push({
      name: 'templates-readonly',
      ok: true,
      detail: '模板/ is gitignored and absent in clean clone (skipped)',
    });
  } else {
    const templates = [
      '模板/本科毕业论文（设计）开题报告.doc',
      '模板/广东财经大学本科毕业论文撰写格式模板（2020年修订）.docx',
    ];
    const missing = templates.filter((t) => {
      const p = join(ROOT, t);
      return !existsSync(p) || statSync(p).size === 0;
    });
    const gitCheck = runCmd('git', ['status', '--porcelain', '--', '模板']);
    const modified = gitCheck.status === 0 && gitCheck.stdout.length > 0;
    const ok = missing.length === 0 && !modified;
    checks.push({
      name: 'templates-readonly',
      ok,
      detail: ok
        ? 'Official university templates intact and unmodified'
        : `missing=[${missing.join(', ')}] gitModified=${modified ? gitCheck.stdout : 'no'}`,
    });
  }
}

// 5. Dual-track logs, preserved archive & sequential ADR numbering (enforced whenever 实施日志/ is present)
{
  const logsDir = join(ROOT, '实施日志');
  if (!existsSync(logsDir)) {
    checks.push({
      name: 'dual-track-logs-and-adr',
      ok: true,
      detail: '实施日志/ is gitignored and absent in clean clone (skipped)',
    });
  } else {
    const requiredLogPaths = [
      '实施日志/实施总账.md',
      '实施日志/决策变更记录.md',
      '实施日志/系统开发日志',
      '实施日志/论文日志',
      '实施日志/日志/2026-11-27.md',
      '实施日志/日志/2026-12-01.md',
      '实施日志/日志/2026-12-02.md',
    ];
    const missingLogs = requiredLogPaths.filter((p) => !existsSync(join(ROOT, p)));

    const adrPath = join(ROOT, '实施日志', '决策变更记录.md');
    let adrOk = false;
    let adrDetail = 'missing';
    if (existsSync(adrPath)) {
      const text = readFileSync(adrPath, 'utf8');
      const nums = [...text.matchAll(/^##\s+ADR-(\d{3})：/gm)].map((m) => Number.parseInt(m[1], 10));
      const expected = nums.map((_, i) => i + 1);
      adrOk = nums.length >= 7 && JSON.stringify(nums) === JSON.stringify(expected);
      adrDetail = `ADR-001..ADR-${String(nums.at(-1) || 0).padStart(3, '0')} (count=${nums.length})`;
    }
    const ok = missingLogs.length === 0 && adrOk;
    checks.push({
      name: 'dual-track-logs-and-adr',
      ok,
      detail: ok ? `Logs intact; ${adrDetail}` : `missing=[${missingLogs.join(', ')}] adr=${adrDetail}`,
    });
  }
}

// 6. Anti-leakage check on evaluation config & frozen protocol
{
  const matrixPath = join(ROOT, 'evaluation', 'ablation_matrix.json');
  const protoPath = join(ROOT, 'evaluation', 'p3_01_frozen_protocol.json');
  const problems = [];
  if (existsSync(matrixPath)) {
    const matrix = JSON.parse(readFileSync(matrixPath, 'utf8'));
    for (const [key, cfg] of Object.entries(matrix)) {
      const split = String(cfg?.example_dataset_split || cfg?.exampleDatasetSplit || '').toUpperCase();
      if (split.includes('DEV') || split.includes('TEST')) {
        problems.push(`ablation_matrix[${key}] leaks split=${split}`);
      }
    }
  }
  if (existsSync(protoPath)) {
    const proto = JSON.parse(readFileSync(protoPath, 'utf8'));
    const jsonStr = JSON.stringify(proto);
    const overlapMatches = [...jsonStr.matchAll(/"overlap_count"\s*:\s*(\d+)/g)];
    for (const m of overlapMatches) {
      if (Number.parseInt(m[1], 10) !== 0) {
        problems.push(`frozen protocol reports non-zero overlap_count=${m[1]}`);
      }
    }
  }
  checks.push({
    name: 'eval-anti-leakage',
    ok: problems.length === 0,
    detail: problems.length === 0 ? 'No DEV/TEST example leakage in evaluation configs' : problems.join('; '),
  });
}

// Optional full CI run (--ci): Maven tests + Vue-tsc type-check
if (runCi) {
  const mvnCmd = process.platform === 'win32' ? 'mvn.cmd' : 'mvn';
  const mvnRes = runCmd(mvnCmd, ['-q', 'test'], join(ROOT, 'backend'));
  checks.push({
    name: 'ci-backend-mvn-test',
    ok: mvnRes.status === 0,
    detail: mvnRes.status === 0 ? 'backend mvn test passed' : (mvnRes.stderr || mvnRes.stdout).slice(-500),
  });

  const npmCmd = process.platform === 'win32' ? 'npm.cmd' : 'npm';
  const feRes = runCmd(npmCmd, ['run', 'type-check'], join(ROOT, 'frontend'));
  checks.push({
    name: 'ci-frontend-type-check',
    ok: feRes.status === 0,
    detail: feRes.status === 0 ? 'frontend vue-tsc --noEmit passed' : (feRes.stderr || feRes.stdout).slice(-500),
  });
}

const allOk = checks.every((c) => c.ok);
const payload = { ok: allOk, mode: runCi ? 'ci' : 'static', checks };
if (asJson) {
  console.log(JSON.stringify(payload, null, 2));
} else {
  for (const c of checks) {
    console.log(`[${c.ok ? 'PASS' : 'FAIL'}] ${c.name}: ${c.detail}`);
  }
}
process.exit(allOk ? 0 : 1);
