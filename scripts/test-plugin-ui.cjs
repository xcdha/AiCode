'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const root = path.join(__dirname, '..');
const assets = path.join(root, 'app/src/main/assets/plugin-ui');
const factory = fs.readFileSync(path.join(root,
  'app/src/main/java/com/bysqh/guru/feature/plugin/presentation/PluginWebViewFactory.kt'), 'utf8');
const uiSource = fs.readFileSync(path.join(assets, 'guru-ui-vue.js'), 'utf8');
const css = fs.readFileSync(path.join(assets, 'ui.css'), 'utf8');

function hostAliases() {
  const resolver = /internal fun resolveHostUiAssetPath\(path: String\): String\?\s*\{([\s\S]*?)\n\}/.exec(factory);
  assert.ok(resolver, 'host resource resolver must preserve public plugin URL aliases');
  assert.match(factory, /val assetPath = resolveHostUiAssetPath\(path\) \?: return null/);
  assert.match(factory, /cachedBytes\(assetPath\)/);
  return Object.fromEntries([...resolver[1].matchAll(/"([^"\n]+)"\s*->\s*"([^"\n]+)"/g)]
    .map(match => [match[1], match[2]]));
}

function loadUi() {
  const events = [];
  const listeners = new Map();
  const links = [];
  const scripts = [];
  const computedVariables = new Map([['--aicode-page-bg', '#ffffff']]);
  const window = {
    addEventListener(name, callback) {
      const entries = listeners.get(name) || [];
      entries.push(callback);
      listeners.set(name, entries);
    },
    dispatchEvent(event) {
      events.push(event);
      for (const listener of listeners.get(event.type) || []) listener(event);
      return true;
    }
  };
  const mountedHooks = [];
  const requestAnimationFrame = callback => setTimeout(() => callback(Date.now()), 0);
  window.requestAnimationFrame = requestAnimationFrame;
  window.innerWidth = 400;
  const context = vm.createContext({
    window, console, setTimeout, clearTimeout, mountedHooks, requestAnimationFrame,
    getComputedStyle() { return { getPropertyValue(name) { return computedVariables.get(name) || ''; } }; }
  });
  vm.runInContext(fs.readFileSync(path.join(assets, 'vue.global.prod.js'), 'utf8'), context);
  window.Vue = context.Vue;
  context.Vue.onMounted = hook => mountedHooks.push(hook);
  context.Vue.onUpdated = () => {};
  vm.runInContext(uiSource, context, { filename: 'guru-ui-vue.js' });
  context.CustomEvent = class CustomEvent {
    constructor(type, options) { this.type = type; this.detail = options.detail; }
  };
  window.CustomEvent = context.CustomEvent;
  const properties = new Map();
  context.document = {
    body: { style: { overflow: '' } },
    activeElement: { isConnected: false, blur() {}, focus() {} },
    documentElement: { style: {
      overflow: '',
      setProperty(name, value) { properties.set(name, value); }
    } },
    head: { appendChild(element) { (element.tagName === 'LINK' ? links : scripts).push(element); } },
    createElement(tagName) {
      return {
        tagName: String(tagName).toUpperCase(),
        attributes: Object.create(null),
        setAttribute(name, value) { this.attributes[name] = String(value); },
        getAttribute(name) {
          if (name === 'href') return this.href ?? this.attributes[name] ?? null;
          return this.attributes[name] ?? null;
        }
      };
    }
  };
  vm.runInContext(fs.readFileSync(path.join(assets, 'guru.js'), 'utf8'), context,
    { filename: 'guru.js' });
  return { window, context, events, listeners, properties, links, scripts, mountedHooks, computedVariables };
}

function classesIn(vnode, result = []) {
  if (!vnode || typeof vnode !== 'object') return result;
  if (vnode.props && typeof vnode.props.class === 'string') {
    result.push(...vnode.props.class.split(/\s+/).filter(Boolean));
  }
  if (Array.isArray(vnode.children)) vnode.children.forEach(child => classesIn(child, result));
  return result;
}

const renderContext = { slots: { default: () => ['fixture'] }, attrs: {}, emit() {} };

test('legacy script URLs resolve to packaged Guru assets through the host handler', () => {
  const aliases = hostAliases();
  for (const [legacy, current] of [
    ['aicode.js', 'guru.js'],
    ['aicode-ui-vue.js', 'guru-ui-vue.js']
  ]) {
    assert.equal(aliases[legacy], current);
    assert.ok(fs.statSync(path.join(assets, current)).isFile());
  }
});

test('unchanged plugin HTML can load both old SDK URLs and current packaged names', () => {
  const aliases = hostAliases();
  const html = '<script src="/__aicode/vue.global.prod.js"></script>' +
    '<script src="/__aicode/aicode-ui-vue.js"></script>' +
    '<script src="/__aicode/aicode.js"></script>';
  for (const match of html.matchAll(/src="\/__aicode\/([^"]+)"/g)) {
    const resolved = aliases[match[1]] || match[1];
    assert.ok(fs.statSync(path.join(assets, resolved)).isFile(), match[1]);
  }
  for (const file of ['guru.js', 'guru-ui-vue.js', 'ui.css', 'vue.global.prod.js']) {
    assert.ok(fs.statSync(path.join(assets, aliases[file] || file)).isFile(), file);
  }
});

test('upstream 子代理配置页 loads its real legacy scripts, mounts AicodeUI and interpolates Vue data', async () => {
  const { window, context } = loadUi();
  const fixturePath = path.join(__dirname, 'fixtures', 'jinghan.subagents-pack.config.html');
  const html = fs.readFileSync(fixturePath, 'utf8');
  const aliases = hostAliases();
  const scriptUrls = [...html.matchAll(/<script src="\/__aicode\/([^"?]+)(?:\?[^" ]*)?"><\/script>/g)]
    .map(match => match[1]);
  const resolved = scriptUrls.map(name => aliases[name] || name);
  assert.deepEqual(scriptUrls, ['vue.global.prod.js', 'aicode-ui-vue.js', 'aicode.js']);
  assert.deepEqual(resolved, ['vue.global.prod.js', 'guru-ui-vue.js', 'guru.js']);
  resolved.forEach(name => assert.ok(fs.statSync(path.join(assets, name)).isFile()));
  assert.match(html, /\.use\(AicodeUI\)\.mount\('#app'\)/);

  context.AicodeUI = window.AicodeUI;
  context.GuruUI = window.GuruUI;
  context.aicode = window.aicode;
  context.guru = window.guru;
  const invokedHandlers = [];
  window.aicode.invoke = (handler, args) => {
    invokedHandlers.push([handler, args]);
    return Promise.resolve({ installed: [{ file: 'explore.md', name: 'Explorer Ready', description: 'Actions are visible' }] });
  };
  const registered = new Map();
  let mountedTarget = null;
  let mountedConfig = null;
  let mountedInstance = null;
  const app = {
    use(plugin) {
      plugin.install({ component(name, value) { registered.set(name, value); } });
      return this;
    },
    mount(target) {
      mountedTarget = target;
      mountedInstance = { ...mountedConfig.data() };
      Object.entries(mountedConfig.methods || {}).forEach(([name, method]) => {
        mountedInstance[name] = method.bind(mountedInstance);
      });
      if (mountedConfig.mounted) mountedConfig.mounted.call(mountedInstance);
      return this;
    }
  };
  context.Vue.createApp = config => { mountedConfig = config; return app; };
  const inline = [...html.matchAll(/<script>\s*([\s\S]*?)<\/script>/g)].at(-1)[1];
  vm.runInContext(inline, context, { filename: 'subagents-pack/config.html:inline' });
  await new Promise(resolve => setTimeout(resolve, 0));
  await Promise.resolve();
  assert.equal(mountedTarget, '#app');
  assert.deepEqual(JSON.parse(JSON.stringify(invokedHandlers)), [['ui.status', {}]]);
  assert.equal(mountedInstance.list[0].name, 'Explorer Ready');
  assert.equal(mountedInstance.list[0].description, 'Actions are visible');
  assert.ok(registered.has('AicodeButton'));
  assert.ok(registered.has('GuruButton'));

  const renderList = window.Vue.compile('<div v-for="a in list" :key="a.file">{{ a.name }} {{ a.description }}</div>');
  const tree = renderList({ list: [{ file: 'explore.md', name: 'Explorer Ready', description: 'Actions are visible' }] });
  assert.equal(tree.children[0].children, 'Explorer Ready Actions are visible');
});

test('legacy and Guru public globals are the same objects and register both 19-tag component namespaces', () => {
  const { window } = loadUi();
  assert.equal(window.aicode, window.guru);
  assert.equal(window.AicodeUI, window.GuruUI);
  assert.equal(window.aicode.invoke, window.guru.invoke);
  const registered = new Map();
  window.AicodeUI.install({ component(name, component) { registered.set(name, component); } });
  assert.equal(registered.size, 38);
  assert.equal(Object.keys(window.AicodeUI.components).filter(name => name.indexOf('Guru') === 0).length, 19);
  for (const name of ['AicodeCard', 'AicodeRow', 'AicodeButton', 'AicodeSwitch', 'AicodeDialog']) {
    const guruName = name.replace(/^Aicode/, 'Guru');
    assert.equal(registered.get(name), window.AicodeUI.components[name]);
    assert.equal(registered.get(guruName), registered.get(name));
  }
});

for (const [name, props, expectedClass] of [
  ['AicodeCard', {}, 'aicode-card'],
  ['AicodeRow', { title: 'Status', subtitle: 'Details', icon: 'book', chevron: true,
    badge: 'On', badgeKind: '', selectable: true, selected: true }, 'aicode-row'],
  ['AicodeButton', { variant: 'primary', compact: true, disabled: false }, 'aicode-button'],
  ['AicodeSwitch', { modelValue: true, disabled: false }, 'aicode-switch']
]) {
  test(name + ' renders DOM classes that exist in the unchanged plugin stylesheet', () => {
    const { window } = loadUi();
    const vnode = window.AicodeUI.components[name].setup(props, renderContext)();
    const classes = classesIn(vnode);
    assert.ok(classes.includes(expectedClass), JSON.stringify(classes));
    for (const className of classes) {
      assert.ok(css.includes('.' + className), 'stylesheet is missing .' + className);
    }
  });
}

test('new Guru Vue tags render with upstream CSS selectors', () => {
  const { window } = loadUi();
  for (const [name, props, oldClass] of [
    ['GuruCard', {}, 'aicode-card'],
    ['GuruField', { label: 'Name' }, 'aicode-field'],
    ['GuruDialog', { modelValue: true, title: 'Confirm' }, 'aicode-dialog-mask']
  ]) {
    const component = window.GuruUI.components[name];
    assert.ok(component, name);
    const emitted = classesIn(component.setup(props, renderContext)());
    assert.ok(emitted.includes(oldClass), name + ': ' + emitted.join(' '));
    for (const className of emitted) assert.ok(css.includes('.' + className), className);
  }
});

test('legacy HTML placeholders and Guru Vue-tag aliases are both supported', () => {
  const html = '<div v-for="a in list">{{ a.name }} {{ a.description }}</div>';
  assert.match(html, /{{\s*a\.name\s*}}/);
  assert.match(html, /{{\s*a\.description\s*}}/);
  const vueTypes = fs.readFileSync(path.join(root, 'plugins/sdk/types/aicode-vue.d.ts'), 'utf8');
  assert.equal([...vueTypes.matchAll(/^    Guru\w+: /gm)].length, 19);
  const globalTypes = fs.readFileSync(path.join(root, 'plugins/sdk/types/aicode.d.ts'), 'utf8');
  assert.match(globalTypes, /const GuruUI: GuruUI/);
  assert.match(globalTypes, /guru: AicodeBridge/);
  const { window } = loadUi();
  for (const name of Object.keys(window.AicodeUI.components)) {
    if (name.indexOf('Guru') === 0) {
      assert.equal(window.AicodeUI.components[name.replace(/^Guru/, 'Aicode')], window.AicodeUI.components[name]);
    }
  }
  assert.match(uiSource, /'aicode-markdown-theme'/);
  assert.match(uiSource, /'aicode-highlight-theme'/);
  assert.match(fs.readFileSync(path.join(root, 'plugins/sdk/types/aicode-vue.d.ts'), 'utf8'), /GuruButton: AicodeComponent/);
});

test('theme changes notify the documented legacy event and the Guru alias once each', () => {
  const { window, events, properties } = loadUi();
  let legacyCount = 0;
  let guruCount = 0;
  window.addEventListener('aicode:theme', () => { legacyCount += 1; });
  window.addEventListener('guru:theme', () => { guruCount += 1; });
  const variables = { '--aicode-page-bg': '#112233', '--aicode-font-scale': '1' };
  window.aicode.applyTheme(variables);
  assert.equal(legacyCount, 1);
  assert.equal(guruCount, 1);
  assert.deepEqual(events.map(event => event.type), ['aicode:theme', 'guru:theme']);
  assert.ok(events.every(event => event.detail === variables));
  assert.equal(properties.get('--aicode-page-bg'), '#112233');
});

test('Markdown theme stylesheet actually follows legacy and Guru alias events', () => {
  const { window, events, listeners, links, mountedHooks, computedVariables } = loadUi();
  assert.equal((listeners.get('aicode:theme') || []).length, 1);
  assert.equal((listeners.get('guru:theme') || []).length, 0);
  window.GuruUI.components.AicodeMarkdown.setup({ text: '# audit' }, {
    slots: {}, attrs: {}, emit() {}
  });
  assert.equal(mountedHooks.length, 1);
  mountedHooks[0]();
  assert.equal(links.length, 2);
  assert.equal(links[0].href, '/__aicode/markdown/github-markdown-light.css');
  assert.equal(links[1].href, '/__aicode/markdown/highlight-github.min.css');

  computedVariables.set('--aicode-page-bg', '#000000');
  window.aicode.applyTheme({ '--aicode-page-bg': '#000000' });
  assert.equal(links[0].href, '/__aicode/markdown/github-markdown-dark.css');
  assert.equal(links[1].href, '/__aicode/markdown/highlight-github-dark.min.css');

  computedVariables.set('--aicode-page-bg', '#ffffff');
  window.guru.applyTheme({ '--guru-page-bg': '#ffffff' });
  assert.equal(links[0].href, '/__aicode/markdown/github-markdown-light.css');
  assert.equal(links[1].href, '/__aicode/markdown/highlight-github.min.css');
  assert.deepEqual(events.map(event => event.type), [
    'aicode:theme', 'guru:theme', 'aicode:theme', 'guru:theme'
  ]);
});
