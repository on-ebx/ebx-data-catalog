#!/usr/bin/env node
/*
 * Audit D-26 (theme): ebx-theme.js applies the perspective's colours to the pages that cannot inherit the screen's
 * tokens - the radial and attribute lineage pages (data-ebx-theme on their iframe) and the help pages (the theme
 * parameter of their link). This test runs the script against a DOM double: known tokens with plain colours are set on
 * the document's root, anything else is dropped. It also checks that each page loads the script before its own one.
 *
 * Usage: node test_theme_tokens.cjs <www/common directory>
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const dir = process.argv[2];
if (!dir) { console.error('usage: test_theme_tokens.cjs <www/common directory>'); process.exit(2); }
let failures = 0;
function check(condition, message) { if (!condition) { failures++; console.error('FAIL: ' + message); } }

const script = fs.readFileSync(path.join(dir, 'jscripts', 'catalog', 'ebx-theme.js'), 'utf8');

/* Runs the script with the iframe attribute (or none) and the page's query string; returns what it set on the root. */
function run(frameTheme, search, cssSupports) {
  const set = {};
  const context = {
    document: { documentElement: { style: { setProperty: (name, value) => { set[name] = value; } } } },
    location: { search: search || '' },
    URLSearchParams,
    CSS: cssSupports === undefined ? undefined : { supports: cssSupports }
  };
  context.window = context;
  context.frameElement = frameTheme === undefined ? null : { getAttribute: name => name === 'data-ebx-theme' ? frameTheme : null };
  vm.createContext(context);
  vm.runInContext(script, context, { filename: 'ebx-theme.js' });
  return { set, exposed: context.ebxThemeTokens };
}

/* from the iframe attribute, as ThemeTokens.declarations() writes it */
let r = run('--ebx-main:#00aaff;--ebx-main-text:#000000;--ebx-main-ink:#0072ab;--ebx-focus:orange;--ebx-second-header:rgb(241,245,249);--ebx-selection:#ccfbf1;');
check(r.set['--ebx-main'] === '#00aaff' && r.set['--ebx-main-text'] === '#000000' && r.set['--ebx-main-ink'] === '#0072ab', 'main, its text and its ink applied from the iframe attribute');
check(r.set['--ebx-focus'] === 'orange' && r.set['--ebx-second-header'] === 'rgb(241,245,249)' && r.set['--ebx-selection'] === '#ccfbf1', 'named and rgb colours applied');
check(Object.keys(r.set).length === 6, 'nothing else set: ' + JSON.stringify(r.set));

/* from the help link's query parameter, URL-encoded */
r = run(undefined, '?theme=' + encodeURIComponent('--ebx-main:#0F766E;--ebx-table-border:#cbd5e1;'));
check(r.set['--ebx-main'] === '#0f766e' && r.set['--ebx-table-border'] === '#cbd5e1', 'tokens applied from the theme parameter, lower-cased');

/* the iframe attribute wins over a query parameter */
r = run('--ebx-main:#111111;', '?theme=' + encodeURIComponent('--ebx-main:#222222;'));
check(r.set['--ebx-main'] === '#111111', 'the iframe attribute is the source inside the journey pane');

/* hostile or foreign values are dropped */
r = run(undefined, '?theme=' + encodeURIComponent('--ebx-main:red}body{display:none;--ebx-focus:url(//evil.example/x);--ebx-header:expression(alert(1));'
  + '--other:#fff;color:#000;--ebx-button:#12345;--ebx-selection:rgba(0,0,0,.5);--ebx-button-text:#000;'));
check(Object.keys(r.set).length === 1 && r.set['--ebx-button-text'] === '#000', 'only the plain colour of a known token is applied: ' + JSON.stringify(r.set));

/* a name the browser does not know as a colour is dropped where CSS.supports exists */
r = run('--ebx-main:notacolour;--ebx-focus:teal;', '', (prop, value) => value !== 'notacolour');
check(!('--ebx-main' in r.set) && r.set['--ebx-focus'] === 'teal', 'CSS.supports filters unknown colour names');

/* nothing given: nothing set, the page keeps its own colours */
r = run(undefined, '');
check(Object.keys(r.set).length === 0, 'no theme, nothing set');
check(r.exposed && typeof r.exposed.parse === 'function', 'parse exposed for the pages');

/* each page loads the theme script first, under a policy that allows the module's own scripts */
function loads(file, src) {
  const html = fs.readFileSync(file, 'utf8');
  const theme = html.indexOf('<script src="' + src);
  check(theme > 0, path.basename(file) + ': does not load ' + src);
  const others = html.slice(theme + 1).search(/<script\s+src=/);
  const policy = /<meta http-equiv="Content-Security-Policy" content="([^"]*)">/.exec(html);
  check(!!policy && /script-src 'self'/.test(policy[1]), path.basename(file) + ": script-src 'self' missing");
  check(theme < html.indexOf('</head>'), path.basename(file) + ': the theme script is not in the head');
  return others;
}
loads(path.join(dir, 'radial-lineage.html'), 'jscripts/catalog/ebx-theme.js');
loads(path.join(dir, 'attribute-lineage.html'), 'jscripts/catalog/ebx-theme.js');
loads(path.join(dir, 'help', 'user-guide.html'), '../jscripts/catalog/ebx-theme.js');
loads(path.join(dir, 'help', 'guide-utilisateur.html'), '../jscripts/catalog/ebx-theme.js');
['radial-lineage.html', 'attribute-lineage.html'].forEach(page => {
  const html = fs.readFileSync(path.join(dir, page), 'utf8');
  check(html.indexOf('ebx-theme.js') < html.indexOf('jscripts/catalog/' + page.replace('.html', '.js')), page + ': the theme script must run before the page script');
  check(/--accent:var\(--ebx-main,#684bc0\)/.test(html), page + ': the page accent no longer follows --ebx-main');
  check(/--accent-ink:var\(--ebx-main-ink,#684bc0\)/.test(html) && /color:var\(--accent-ink\)/.test(html), page + ': accent text does not use --ebx-main-ink');
});

if (failures) { console.error(failures + ' failure(s)'); process.exit(1); }
console.log('PASS: theme tokens of the static pages (ebx-theme.js)');
