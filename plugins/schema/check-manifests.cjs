'use strict';

const fs = require('node:fs');
const path = require('node:path');
const Ajv2020 = require('ajv/dist/2020');
const semver = require('semver');

const root = path.join(__dirname, '..');
const schema = JSON.parse(fs.readFileSync(path.join(__dirname, 'plugin.schema.json'), 'utf8'));
const validateSchema = new Ajv2020({ allErrors: true, strict: false }).compile(schema);
const HOST_API_VERSION = '1.1.0';
const PACKAGE_PATH_KEYS = new Set([
  'entry', 'file', 'configPage', 'page', 'pageFile', 'grammar', 'inputSchema'
]);
const EXTENSION = /^[a-z0-9_+-]{1,20}$/;

function normalizeManifestForSchema(value, parentKey = null, grandparentKey = null) {
  if (Array.isArray(value)) {
    return value.map((item) => {
      if (typeof item === 'string' && parentKey === 'extensions') return item.trim().toLowerCase();
      if (typeof item === 'string' && parentKey === 'filenames') return item.trim();
      return normalizeManifestForSchema(item, null, parentKey);
    });
  }
  if (typeof value === 'string') {
    if (['entry', 'configPage', 'grammar', 'icon', 'pluginApi'].includes(parentKey) ||
        (parentKey === 'file' && grandparentKey === 'dependencies')) return value.trim();
    return value;
  }
  if (value === null || typeof value !== 'object') return value;
  return Object.fromEntries(Object.entries(value).map(([key, item]) => [
    key,
    normalizeManifestForSchema(item, key, parentKey)
  ]));
}

function isSafeRelativePackagePath(value) {
  if (typeof value !== 'string' || value.length === 0 || value.length > 200) return false;
  if (value.startsWith('/') || value.includes('\\') || /[\u0000-\u001f\u007f-\u009f]/u.test(value)) return false;
  const segments = value.split('/');
  return segments.length <= 8 && segments.every((segment) => segment.length > 0 && segment !== '.' && segment !== '..');
}

function checkSemanticConsistency(manifest) {
  const errors = [];
  const walk = (value, at = '$', parent = null, key = null) => {
    if (Array.isArray(value)) {
      if (key === 'extensions' || key === 'filenames') {
        const normalized = new Set();
        value.forEach((entry, index) => {
          const itemAt = `${at}[${index}]`;
          if (typeof entry !== 'string') {
            errors.push(`${itemAt}: ${key} entry must be a string`);
            return;
          }
          const canonical = key === 'extensions' ? entry.trim().toLowerCase() : entry.trim();
          const valid = key === 'extensions' ? EXTENSION.test(canonical) : /^[A-Za-z0-9_.+-]{1,64}$/.test(canonical);
          if (!valid) errors.push(`${itemAt}: normalized ${key} value is invalid (${JSON.stringify(canonical)})`);
          if (normalized.has(canonical)) errors.push(`${itemAt}: duplicate ${key} after normalization (${JSON.stringify(canonical)})`);
          normalized.add(canonical);
        });
      }
      value.forEach((item, index) => walk(item, `${at}[${index}]`, value, key));
      return;
    }
    if (!value || typeof value !== 'object') return;

    for (const [childKey, child] of Object.entries(value)) {
      const childAt = `${at}.${childKey}`;
      if (PACKAGE_PATH_KEYS.has(childKey) && typeof child === 'string') {
        const trimPath = ['entry', 'configPage', 'grammar'].includes(childKey) ||
          (childKey === 'file' && at.endsWith('.dependencies'));
        const hostPath = trimPath ? child.trim() : child;
        if (!isSafeRelativePackagePath(hostPath)) {
          errors.push(`${childAt}: must be a normalized safe relative package path (1..200 chars, 1..8 segments, no empty, . or .. segments, backslash, absolute path, or control character)`);
        }
      }
      if (childKey === 'icon' && at === '$' && typeof child === 'string') {
        const hostIcon = child.trim();
        const isBuiltin = /^[a-z][a-z0-9-]{0,31}$/.test(hostIcon);
        const isAsset = /\.(png|webp)$/i.test(hostIcon);
        if (!isBuiltin && (!isAsset || !isSafeRelativePackagePath(hostIcon))) {
          errors.push(`${childAt}: must be a built-in icon id or a safe relative .png/.webp package path`);
        }
      }
      if (childKey === 'entry' && typeof child === 'string' && value.type) {
        const entryPath = child.trim();
        const valid = value.type === 'javascript'
          ? /\.(js|mjs|cjs)$/i.test(entryPath)
          : value.type === 'python' && /\.py$/i.test(entryPath);
        if (!valid) errors.push(`${childAt}: extension does not match runtime.type ${JSON.stringify(value.type)}`);
      }
      if ((childKey === 'page' || childKey === 'pageFile' || childKey === 'configPage') && typeof child === 'string' &&
          !/\.(html|htm)$/i.test(childKey === 'configPage' ? child.trim() : child)) {
        errors.push(`${childAt}: must end in .html or .htm`);
      }
      if ((childKey === 'grammar' || childKey === 'inputSchema') && typeof child === 'string' &&
          !/\.json$/i.test(childKey === 'grammar' ? child.trim() : child)) {
        errors.push(`${childAt}: must end in .json`);
      }
      if (childKey === 'file' && typeof child === 'string') {
        const parentLocation = at;
        const requiredSuffix = parentLocation.includes('.themes[') || parentLocation.includes('.mcp[') ? '.json' :
          parentLocation.includes('.skills[') || parentLocation.includes('.agents[') ? '.md' : null;
        if (requiredSuffix && !child.toLowerCase().endsWith(requiredSuffix)) {
          errors.push(`${childAt}: must end in ${requiredSuffix}`);
        }
        if (parentLocation.endsWith('.dependencies') && value.tool) {
          const suffix = value.tool === 'npm' ? '.json' : value.tool === 'pip' ? '.txt' : null;
          const hostFile = child.trim();
          if (suffix && !hostFile.toLowerCase().endsWith(suffix)) errors.push(`${childAt}: ${value.tool} dependencies file must end in ${suffix}`);
        }
      }
      walk(child, childAt, value, childKey);
    }
  };
  walk(manifest);

  if (manifest && typeof manifest.id === 'string' && typeof manifest.publisher === 'string' &&
      manifest.id.split('.')[0] !== manifest.publisher) {
    errors.push('publisher must match the first id segment exactly');
  }
  if (Array.isArray(manifest?.contributes?.themes)) {
    const ids = new Set();
    for (const theme of manifest.contributes.themes) {
      if (typeof theme?.id !== 'string') continue;
      if (ids.has(theme.id)) errors.push(`contributes.themes: duplicate id ${theme.id}`);
      ids.add(theme.id);
    }
  }
  if (Array.isArray(manifest?.contributes?.uiEntries)) {
    for (const [index, entry] of manifest.contributes.uiEntries.entries()) {
      if (entry?.when && entry.slot !== 'editor.selection.menu') {
        errors.push(`contributes.uiEntries[${index}].when: only editor.selection.menu accepts a file filter`);
      }
    }
  }
  return errors;
}

function validateManifest(manifest) {
  const errors = [];
  const schemaInput = normalizeManifestForSchema(manifest);
  if (!validateSchema(schemaInput)) {
    errors.push(...validateSchema.errors.map((error) => `${error.instancePath || '$'}: ${error.message}`));
  }
  if (manifest === null || typeof manifest !== 'object' || Array.isArray(manifest)) {
    errors.push('manifest root must be an object');
    return errors;
  }

  errors.push(...checkSemanticConsistency(manifest));
  const range = manifest.engines?.pluginApi;
  if (typeof range === 'string' && !semver.satisfies(HOST_API_VERSION, range)) {
    errors.push(`engines.pluginApi: ${range} does not include ${HOST_API_VERSION}`);
  }
  const contributes = manifest.contributes ?? {};
  const needsRuntime = ['tools', 'hooks', 'executionBackends', 'workflows', 'sessions']
    .some((key) => contributes[key]?.length > 0) || contributes.uiEntries?.some((entry) => entry.handler);
  if (needsRuntime && !manifest.runtime) errors.push('runtime: required by runtime contributions');
  if (Array.isArray(contributes.themes) && contributes.themes.length > 0) {
    if (manifest.runtime) errors.push('runtime: static theme packages cannot declare runtime');
    if (manifest.configPage) errors.push('configPage: static theme packages cannot declare configPage');
    if (Object.keys(contributes).some((key) => key !== 'themes')) {
      errors.push('contributes: static theme packages may contain only themes');
    }
  }
  return errors;
}

function checkFixtures() {
  const fixtures = JSON.parse(fs.readFileSync(path.join(root, 'sdk/test/fixtures/contracts.json'), 'utf8'));
  const errors = [];
  for (const [key, valid] of [['validManifests', true], ['invalidManifests', false]]) {
    if (!Array.isArray(fixtures[key]) || fixtures[key].length === 0) {
      errors.push(`${key}: expected a nonempty array`);
      continue;
    }
    fixtures[key].forEach((manifest, index) => {
      const result = validateManifest(manifest);
      if ((result.length === 0) !== valid) {
        errors.push(`${key}[${index}] ${manifest?.id ?? '<missing id>'}: ${result.join('; ') || 'unexpectedly valid'}`);
      }
    });
  }
  return { fixtures, errors };
}

function collectManifests() {
  const manifests = [path.join(root, 'template/plugin.json')];
  for (const entry of fs.readdirSync(path.join(root, 'samples'), { withFileTypes: true })) {
    const file = path.join(root, 'samples', entry.name, 'plugin.json');
    if (entry.isDirectory() && fs.existsSync(file)) manifests.push(file);
  }
  return manifests;
}

function checkManifests() {
  const errors = [];
  const manifests = collectManifests();
  for (const file of manifests) {
    const relativeFile = path.relative(root, file).split(path.sep).join('/');
    let manifest;
    try {
      manifest = JSON.parse(fs.readFileSync(file, 'utf8'));
    } catch (error) {
      errors.push(`${relativeFile}: JSON parse failed: ${error.message}`);
      continue;
    }
    errors.push(...validateManifest(manifest).map((error) => `${relativeFile}: ${error}`));
  }
  const checked = checkFixtures();
  errors.push(...checked.errors.map((error) => `sdk/test/fixtures/contracts.json: ${error}`));
  return { manifests, fixtures: checked.fixtures, errors };
}

function main() {
  const result = checkManifests();
  if (result.errors.length) {
    console.error(result.errors.join('\n'));
    process.exitCode = 1;
    return;
  }
  console.log(
    `插件清单全部合法：${result.manifests.length} 份；PluginApi ${HOST_API_VERSION}；共享 fixture ${result.fixtures.validManifests.length} 合法 / ${result.fixtures.invalidManifests.length} 非法`
  );
}

module.exports = {
  HOST_API_VERSION,
  checkFixtures,
  checkManifests,
  checkSemanticConsistency,
  isSafeRelativePackagePath,
  main,
  validateManifest
};

if (require.main === module) main();
