#!/usr/bin/env node
/*
 * The two static lineage pages (radial and attribute lineage) render what the catalog REST API returns:
 * scanned names, steward input, imported lineage. This test runs each page's script against a minimal
 * DOM double and a REST double, once with hostile values in every field and once with ordinary ones, and
 * checks what reaches the HTML sinks (innerHTML, src, href, attributes).
 *
 * It proves the escaping of the generated markup; it does not prove how a browser lays the page out.
 *
 * Usage: node test_lineage_pages.cjs <directory holding the two pages>
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const bundle = require('./bundle.cjs');
/* Audit D-23: the journey pane hands each page its texts (data-messages on the iframe); the test does the same. */
const PREFIX = { 'radial-lineage.html': 'radial.js.', 'attribute-lineage.html': 'attribute.js.' };

const dir = process.argv[2];
if (!dir) { console.error('usage: test_lineage_pages.cjs <www/common directory>'); process.exit(2); }

let failures = 0;
function check(condition, message) { if (!condition) { failures++; console.error('FAIL: ' + message); } }

/* One payload for every text field: breaks out of an element, of a double-quoted and of a single-quoted attribute. */
const HOSTILE = '"\'><img src=x onerror=PWN()>';
const ESCAPED = '&quot;&#39;&gt;&lt;img src=x onerror=PWN()&gt;';

/* The page's script: the inline block, or the file a <script src> names next to the page. */
function pageScript(file) {
  const html = fs.readFileSync(file, 'utf8');
  /* audit D-26: ebx-theme.js (the perspective's colours, shared by the pages) comes first; the page's own script is the other one */
  const external = (html.match(/<script\s+src="[^"]+"\s*><\/script>/g) || []).map(tag => /src="([^"?]+)/.exec(tag)[1]).filter(src => !/\/ebx-theme\.js$/.test(src)).map(src => [null, src])[0];
  if (external) return { html, script: fs.readFileSync(path.join(path.dirname(file), external[1]), 'utf8'), external: external[1] };
  const inline = /<script>([\s\S]*?)<\/script>/.exec(html);
  if (!inline) throw new Error('no script in ' + file);
  return { html, script: inline[1], external: null };
}

/* A DOM double that accepts anything the pages do and records what they write into HTML sinks. */
function environment(responses, search, messages) {
  const sinks = [];
  const byId = {};
  const listeners = {}, focused = [], clicked = [];
  function element(tag) {
    const classes = new Set();
    const store = {
      tagName: String(tag || 'div').toUpperCase(), children: [], style: { cssText: '' }, dataset: {}, attributes: {},
      classList: {
        add: c => classes.add(c), remove: c => classes.delete(c), contains: c => classes.has(c),
        toggle: (c, on) => { if (on === undefined ? !classes.has(c) : on) classes.add(c); else classes.delete(c); }
      },
      textContent: '', value: '100'
    };
    return new Proxy(store, {
      get(target, key) {
        if (key in target) return target[key];
        switch (key) {
          case 'appendChild': return child => { target.children.push(child); return child; };
          case 'querySelector': return () => element('div');
          case 'querySelectorAll': return () => [];
          case 'setAttribute': return (name, value) => { target.attributes[name] = String(value); sinks.push({ kind: 'attribute', name: String(name), value: String(value) }); };
          case 'getAttribute': return name => target.attributes[name];
          case 'getBoundingClientRect': return () => ({ left: 0, top: 0, right: 100, bottom: 20, width: 100, height: 20 });
          case 'closest': return () => null;
          case 'focus': return () => { focused.push(target.id); };
          case 'click': return () => { clicked.push(target.id); if (typeof target.onclick === 'function') target.onclick({ stopPropagation() {} }); };
          case 'addEventListener': case 'remove': case 'setPointerCapture': return () => {};
          case 'offsetWidth': case 'clientWidth': return 1200;
          case 'offsetHeight': case 'clientHeight': return 800;
          default: return undefined;
        }
      },
      set(target, key, value) {
        if (key === 'innerHTML') sinks.push({ kind: 'html', value: String(value) });
        if (key === 'src' || key === 'href') sinks.push({ kind: key, value: String(value) });
        target[key] = value;
        return true;
      }
    });
  }
  const document = {
    getElementById: id => byId[id] || (byId[id] = (() => { const e = element('div'); e.id = id; return e; })()),
    createElement: element, createElementNS: (ns, tag) => element(tag),
    querySelector: () => element('div'), querySelectorAll: () => [],
    addEventListener: (type, listener) => { listeners[type] = listener; }
  };
  const location = { search, pathname: '/ebx-data-catalog/www/common/page.html' };
  const context = {
    document, location, console, URLSearchParams, Promise, Math, Date, JSON, Number, String, Object, Array, Set,
    isFinite, encodeURIComponent, decodeURIComponent,
    requestAnimationFrame: () => 0,
    fetch: url => {
      const key = Object.keys(responses).find(k => String(url).indexOf(k) >= 0);
      return Promise.resolve(key ? { ok: true, status: 200, json: () => Promise.resolve(JSON.parse(JSON.stringify(responses[key]))) } : { ok: false, status: 404 });
    }
  };
  context.window = context;
  context.top = { location: { pathname: '/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/Asset' } };
  context.parent = context;
  context.frameElement = { getAttribute: name => name === 'data-messages' ? JSON.stringify(messages || {}) : null };
  context.addEventListener = () => {};
  vm.createContext(context);
  return { context, sinks, byId, listeners, focused, clicked };
}

function settle() { return new Promise(resolve => setImmediate(() => setImmediate(() => setImmediate(resolve)))); }

/* The REST answers for asset 1, with `text` in every string field and `count` in every numeric one. */
function responses(text, count, systemId, url, logo) {
  const node = (id, extra) => Object.assign({ id, name: text, qualifiedName: text, kind: text, source: text, platform: text, logo, url }, extra || {});
  const attribute = (id, name) => ({ id, name, type: text, position: count, in: count, out: count });
  return {
    '/lineage/attributes': {
      node: node('1'), columnsTotal: count, truncated: false,
      attributes: [attribute('', ''), attribute('c1', 'Identification/' + text), attribute('c2', 'Address/' + text)],
      up: { total: count, systems: [node(systemId, { links: count, origin: text })] },
      down: { total: count, systems: [node('9', { links: count, origin: 'DECLARED' })] },
      pairs: { up: [[systemId, 'c1', text, count], [systemId, 'c2', 'DECLARED', count]], down: [['9', 'c1', 'OPENLINEAGE', count]] }
    },
    '/lineage/links': {
      asset: '1', total: count, truncated: true,
      edges: [
        { id: 'e:1', from: systemId, to: '1', fromColumn: 'x1', toColumn: 'c1', origin: text, job: text, transformation: text, transformationType: text, annotation: text },
        { id: 'e:2', from: '1', to: '9', fromColumn: 'c1', toColumn: 'y1', origin: 'DECLARED', job: '', transformation: 'fk(' + text + ')', transformationType: 'IDENTITY', annotation: '' }
      ],
      columns: { '1': [{ id: 'c1', name: text }], '9': [{ id: 'y1', name: text }], [systemId]: [{ id: 'x1', name: text }] }
    },
    '/lineage/neighbors': {
      focus: systemId, direction: 'up', total: count, truncated: false, next: -1,
      nodes: [node('20', { links: count, upCount: count, downCount: count })],
      edges: [{ id: 't:20', from: '20', to: systemId, links: count, origin: text, job: text }]
    }
  };
}

const DRIVE = {
  'radial-lineage.html':
    'SATS.forEach(function(s){ openDrawerSat(s); });',
  'attribute-lineage.html':
    'draw(); select({t:"a",id:ATTR[1].id,a:ATTR[1]});'
};
const DRIVE_AGAIN = {
  'radial-lineage.html':
    'SATS.forEach(function(s){ openDrawerSat(s); }); FACETS.forEach(function(f){ activeFac=f.id; activeAttr=null; openDrawerFacet(f); activeAttr=f.attrs[0].id; openDrawerFacet(f); }); activeAttr=null; activeFac=null;'
    + 'SATS.filter(function(s){return s.hop===1;}).forEach(function(s,i){ s.visible = i%2===0; }); openDrawerOverflow("up"); openDrawerOverflow("down"); setMaxHop(2);',
  'attribute-lineage.html':
    'Object.keys(SYS.L).forEach(function(k){ select({t:"s",side:"L",k:k}); }); Object.keys(SYS.R).forEach(function(k){ select({t:"s",side:"R",k:k}); });'
};

async function run(page, answers, lang) {
  const source = pageScript(path.join(dir, page));
  const env = environment(answers, '?id=1', bundle.dictionary(lang || 'en', PREFIX[page]));
  /* the page's let/const stay private to the evaluation (as under a module loader): __evalIn runs the drivers inside it, under node's vm and under tools/js_shim.js alike */
  vm.runInContext(source.script + '\n;this.__evalIn = function (c) { return eval(c); };', env.context, { filename: page });
  await settle();
  env.context.__evalIn(DRIVE[page]);
  await settle();
  env.context.__evalIn(DRIVE_AGAIN[page]);
  await settle();
  if (page === 'attribute-lineage.html') { env.context.__evalIn('select(st.sel)'); await settle(); }
  else { env.context.__evalIn('SATS.forEach(function(s){ openDrawerSat(s); });'); await settle(); }
  return { source, env };
}

async function hostile(page) {
  const { env } = await run(page, responses(HOSTILE, HOSTILE, '7' + HOSTILE, 'javascript:PWN()', 'https://evil.example/x.svg'));
  const html = env.sinks.filter(s => s.kind === 'html').map(s => s.value);
  check(html.some(v => v.indexOf(ESCAPED) >= 0), page + ': the hostile text never reached the page escaped (the scenario did not run)');
  html.forEach(v => {
    check(v.indexOf('<img src=x') < 0, page + ': an element was injected: ' + v.slice(0, 300));
    check(v.indexOf('"\'>') < 0, page + ': a raw quote sequence reached the markup: ' + v.slice(0, 300));
    check(v.indexOf('javascript:') < 0, page + ': a javascript: link reached the markup');
    check(v.indexOf('evil.example') < 0, page + ': an image of another host reached the markup');
    check(!/<[^>]*\son[a-z]+\s*=/i.test(v.split(ESCAPED).join('')), page + ': generated markup carries an inline handler: ' + v.slice(0, 300));
    check(v.indexOf('NaN') < 0 && v.indexOf('undefined') < 0, page + ': a count that is not a number was written as is: ' + v.slice(0, 300));
  });
  env.sinks.filter(s => s.kind === 'src' || s.kind === 'href').forEach(s => {
    check(!/^\s*javascript:/i.test(s.value) && s.value.indexOf('evil.example') < 0, page + ': ' + s.kind + ' set to ' + s.value);
  });
  env.sinks.filter(s => s.kind === 'attribute').forEach(s => {
    check(!/^on/i.test(s.name), page + ': handler attribute ' + s.name + ' set from script');
  });
}

/* The same page in French: the texts follow the dictionary the pane hands over, none is left in English. */
async function french(page) {
  const url = '/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/Asset?workspaceDisplay=record%3A.%2Fid%3D7';
  const { env } = await run(page, responses('Customer', 3, '7', url, '/ebx-connectors/www/common/images/connect/logos/Kafka.svg'), 'fr');
  const html = env.sinks.filter(s => s.kind === 'html').map(s => s.value).join('\n');
  if (page === 'radial-lineage.html') {
    check(html.indexOf('Correspondances vers Customer') >= 0, page + ': the French drawer title is missing: ' + html.slice(0, 300));
    check(html.indexOf('Mappings into') < 0 && html.indexOf('Hide from canvas') < 0, page + ': English text left in the French page');
  } else {
    check(html.indexOf('correspondance') >= 0, page + ': the French card footer is missing');
    check(!/\b\d+ mappings?\b/.test(html) && html.indexOf('more sources') < 0, page + ': English text left in the French page');
  }
}

async function ordinary(page) {
  const url = '/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/Asset?workspaceDisplay=record%3A.%2Fid%3D7';
  const { env } = await run(page, responses('Customer', 3, '7', url, '/ebx-connectors/www/common/images/connect/logos/Kafka.svg'));
  const html = env.sinks.filter(s => s.kind === 'html').map(s => s.value).join('\n');
  check(html.indexOf('Customer') >= 0, page + ': ordinary names are no longer rendered');
  if (page === 'radial-lineage.html') {
    check(html.indexOf('Mappings into Customer') >= 0, page + ': the drawer title lost the asset name');
    check(html.indexOf('radial.js.') < 0 && html.indexOf('mapsInto') < 0, page + ': a text was shown by its key: the bundle lacks it');
    check(/\d+ mappings/.test(html), page + ': the mapping count is no longer rendered');
    check(html.indexOf('fk(Customer)') >= 0, page + ': the column mappings are no longer rendered');
  } else {
    check(html.indexOf('href="' + url.replace(/&/g, '&amp;') + '"') >= 0, page + ': the link to a system record is no longer rendered');
    check(html.indexOf('data-c="L:7"') >= 0, page + ': the system cards lost their key');
    check(env.sinks.some(s => s.kind === 'href' && s.value === url), page + ': the link to the asset record is no longer set');
  }
}

/* What the page itself declares: a policy, and nothing the policy would block. */
function declared(page) {
  const { html, external } = pageScript(path.join(dir, page));
  const policy = /<meta http-equiv="Content-Security-Policy" content="([^"]*)">/.exec(html);
  check(!!policy, page + ': no Content-Security-Policy meta tag');
  if (!policy) return;
  const directives = {};
  policy[1].split(';').forEach(d => { const parts = d.trim().split(/\s+/); if (parts[0]) directives[parts[0]] = parts.slice(1); });
  check((directives['default-src'] || []).join(' ') === "'none'", page + ": default-src is not 'none'");
  check(html.indexOf(policy[0]) < html.indexOf('<style'), page + ': the policy must come before the first style or script');
  const scripts = directives['script-src'] || [];
  if (scripts.indexOf("'unsafe-inline'") < 0) {
    check(!!external, page + ': script-src forbids inline scripts but the page still has one');
    check(!/<script>/.test(html), page + ': an inline script block would be blocked');
    check(!/<[^>]*\son[a-z]+\s*=/i.test(html.replace(/<!--[\s\S]*?-->/g, '').replace(/<meta[^>]*>/g, '')), page + ': an inline handler in the markup would be blocked');
  }
  check((directives['style-src'] || []).indexOf("'unsafe-inline'") >= 0, page + ': the page has a style block and style attributes; style-src must allow them');
  const urls = (html.match(/(?:src|href)="(?!data:)([^"]+)"/g) || []).filter(u => /"(?:[a-z]+:)?\/\//i.test(u));
  check(urls.length === 0, page + ': loads from another host: ' + urls.join(', '));
}

/* Audit D-26: the radial view with the keyboard - cards are labelled buttons naming their origin, arrows move between
   them, Enter opens, Escape closes. */
async function keyboard() {
  const page = 'radial-lineage.html';
  const url = '/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/Asset?workspaceDisplay=record%3A.%2Fid%3D7';
  const { env } = await run(page, responses('Customer', 3, '7', url, '/ebx-connectors/www/common/images/connect/logos/Kafka.svg'));
  const keydown = env.listeners.keydown;
  check(typeof keydown === 'function', page + ': no keyboard handler');
  if (typeof keydown !== 'function') return;
  const labels = env.sinks.filter(s => s.kind === 'attribute' && s.name === 'aria-label').map(s => s.value);
  check(labels.some(v => /^Customer, (Source|Target), (Declared|Observed|Structural|Several origins|Unknown), \d+ mapping/.test(v)), page + ': a card label does not name its origin: ' + labels.slice(0, 5));
  check(env.sinks.some(s => s.kind === 'attribute' && s.name === 'tabindex' && s.value === '0'), page + ': no focusable card');
  const ids = env.context.__evalIn('SATS.map(function(s){ return s.id; })');
  env.context.__evalIn('SATS.forEach(function(s){ var el=document.getElementById("sat-"+s.id); el.style.display="block"; })');
  const card = env.context.document.createElement('div');
  card.classList.add('sat'); card.id = 'sat-' + ids[0]; card.setAttribute('role', 'button');
  let prevented = 0;
  const press = (key, target) => keydown({ key, target, preventDefault() { prevented++; } });
  press('ArrowRight', card);
  check(env.focused[env.focused.length - 1] === 'sat-' + ids[1 % ids.length], page + ': ArrowRight did not move to the next card: ' + env.focused);
  press('ArrowLeft', card);
  check(env.focused[env.focused.length - 1] === 'sat-' + ids[ids.length - 1], page + ': ArrowLeft did not wrap to the last card: ' + env.focused);
  press('Home', card);
  check(env.focused[env.focused.length - 1] === 'hub', page + ': Home did not reach the hub');
  press('Enter', card);
  check(env.clicked.indexOf('sat-' + ids[0]) >= 0, page + ': Enter did not open the card');
  env.context.__evalIn('openDrawerSat(SATS[0]); document.getElementById("drawer").classList.add("open");');
  press('Escape', card);
  check(!env.byId.drawer.classList.contains('open'), page + ': Escape did not close the panel');
  check(prevented >= 5, page + ': the handled keys must not reach the page: ' + prevented);
}

(async () => {
  for (const page of ['radial-lineage.html', 'attribute-lineage.html']) {
    await hostile(page);
    await ordinary(page);
    await french(page);
    declared(page);
  }
  await keyboard();
  if (failures) { console.error(failures + ' check(s) failed'); process.exit(1); }
  console.log('PASS: lineage pages escape catalog values (hostile names, ids, links, logos, counts) and still render ordinary ones; declared policy matches what the pages load; the radial view works with the keyboard');
})().catch(error => { console.error(error); process.exit(1); });
