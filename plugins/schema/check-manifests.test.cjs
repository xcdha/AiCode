'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const {
  HOST_API_VERSION,
  checkFixtures,
  validateManifest
} = require('./check-manifests.cjs');

const root = path.join(__dirname, '..');
const readManifest = (relative) => JSON.parse(fs.readFileSync(path.join(root, relative), 'utf8'));

function messages(manifest) {
  return validateManifest(manifest).join('\n');
}

test('merged contract fixtures contain both branches and are parsed by Ajv 2020 plus semver', () => {
  const { fixtures, errors } = checkFixtures();
  assert.deepEqual(errors, []);
  assert.ok(fixtures.validManifests.some((item) => item.id === '中文.示例插件'));
  assert.ok(fixtures.invalidManifests.some((item) => item.id === '中文.示例插件'));
  assert.ok(fixtures.invalidManifests.some((item) => item.id === 'community.theme-runtime'));
  assert.equal(fixtures.validManifests.length, 9);
  assert.equal(fixtures.invalidManifests.length, 17);
});

test('publisher must match the first plugin id segment exactly, including CJK IDs', () => {
  const valid = readManifest('samples/community.demo-kit/plugin.json');
  const chinese = {
    ...valid,
    id: '中文.示例插件',
    publisher: '中文',
    name: { default: 'Chinese plugin', 'zh-CN': '中文插件' }
  };
  assert.deepEqual(validateManifest(chinese), []);
  assert.match(messages({ ...chinese, publisher: '作者' }), /publisher must match the first id segment exactly/);
});

test('package paths reject non-normalized traversal, empty segments, absolute paths, and backslashes', () => {
  const base = readManifest('samples/community.demo-kit/plugin.json');
  for (const entry of ['../main.js', 'src//main.js', 'src/./main.js', '/main.js', 'src\\main.js']) {
    const errors = messages({ ...base, runtime: { type: 'javascript', entry } });
    assert.match(errors, /runtime\.entry/, entry);
  }
  assert.deepEqual(validateManifest({ ...base, runtime: { type: 'javascript', entry: 'dist/main.js' } }), []);
  assert.deepEqual(validateManifest({ ...base, runtime: { type: 'javascript', entry: ' dist/main.js ' } }), []);
});

test('runtime and contributed asset extensions agree with their declared kinds', () => {
  const base = readManifest('samples/community.demo-kit/plugin.json');
  assert.match(messages({ ...base, runtime: { type: 'javascript', entry: 'dist/main.py' } }), /extension does not match runtime\.type/);
  assert.match(messages({ ...base, icon: 'images/icon.svg' }), /built-in icon id or a safe relative \.png\/\.webp package path/);
  assert.match(messages({ ...base, icon: 'images/\.\./icon.png' }), /icon: must be a built-in icon id or a safe relative \.png/);
});

test('extension comparisons use the host normalized lowercase form and catch normalized duplicates', () => {
  const language = readManifest('samples/language-demo/plugin.json');
  const upperCase = structuredClone(language);
  upperCase.contributes.languages[0].extensions = ['DEMO'];
  upperCase.contributes.languages[0].filenames = [' DemoFile '];
  upperCase.contributes.languages[0].grammar = ' syntaxes/demo.tmLanguage.json ';
  assert.deepEqual(validateManifest(upperCase), []);

  const duplicate = structuredClone(language);
  duplicate.contributes.languages[0].extensions = ['demo', ' DEMO '];
  assert.match(messages(duplicate), /duplicate extensions after normalization/);
});

test('editor file filters are restricted to editor.selection.menu', () => {
  const base = readManifest('samples/editor-actions/plugin.json');
  const invalid = structuredClone(base);
  invalid.contributes.uiEntries[0].slot = 'chat.header.menu';
  invalid.contributes.uiEntries[0].when = { extensions: ['json'] };
  assert.match(messages(invalid), /only editor\.selection\.menu accepts a file filter/);
});

test('host plugin API version is the declared semver compatibility baseline', () => {
  assert.equal(HOST_API_VERSION, '1.1.0');
  const base = readManifest('samples/community.demo-kit/plugin.json');
  assert.deepEqual(validateManifest({ ...base, engines: { pluginApi: '^1.0.0' } }), []);
  assert.match(messages({ ...base, engines: { pluginApi: '^2.0.0' } }), /does not include 1\.1\.0/);
});
