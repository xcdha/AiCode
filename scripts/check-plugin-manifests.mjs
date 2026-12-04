#!/usr/bin/env node
/** Use the complete Ajv 2020 + semver checker shared by local runs and CI. */
import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const require = createRequire(import.meta.url);
const checkerPath = resolve(root, 'plugins/schema/check-manifests.cjs');

function loadChecker() {
  try {
    return require(checkerPath);
  } catch (error) {
    if (!error || error.code !== 'MODULE_NOT_FOUND' || !/(?:ajv\/dist\/2020|semver)/.test(error.message)) {
      throw error;
    }
    console.log('Installing locked plugin-checker dependencies with npm ci --prefix plugins');
    const install = spawnSync('npm', ['ci', '--prefix', 'plugins'], {
      cwd: root,
      stdio: 'inherit'
    });
    if (install.error) throw install.error;
    if (install.status !== 0) {
      process.exitCode = install.status ?? 1;
      return null;
    }
    return require(checkerPath);
  }
}

const checker = loadChecker();
if (checker) checker.main();
