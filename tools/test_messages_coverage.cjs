#!/usr/bin/env node
/*
 * Audit D-23: every text a screen asks for exists in the bundles. The scripts and pages read their texts from a
 * dictionary the Java side hands them (Messages.dictionary): a key missing from the bundle would show as the key itself.
 * This test reads each script, page and screen class, collects the literal keys it asks for and checks them against
 * Messages_en.properties and Messages_fr.properties (same keys, MessagesBundleTest). Keys built at run time
 * ('status.'+s) are listed explicitly below.
 *
 * Usage: node test_messages_coverage.cjs <repository root>
 */
const fs = require('fs');
const path = require('path');
const bundle = require('./bundle.cjs');

const root = process.argv[2] || path.join(__dirname, '..');
const main = path.join(root, 'ebx-data-catalog', 'src', 'main');
const ui = path.join(main, 'resources', 'com', 'on', 'ebx', 'catalog', 'ebx', 'ui');
const www = path.join(main, 'webapp', 'www', 'common');
const java = path.join(main, 'java', 'com', 'on', 'ebx', 'catalog');
const en = bundle.load('en'), fr = bundle.load('fr');
let failures = 0, checked = 0;
function fail(message) { failures++; console.error('FAIL: ' + message); }

/* The literal keys of tr(...) calls: every quoted string of the first argument that is not a key prefix ('x.'+v). */
function trKeys(text, name) {
  const keys = new Set();
  const re = new RegExp('(?:^|[^\\w.])' + name + '\\(\\s*((?:[^,()]|\\([^()]*\\))*)', 'g');
  let m;
  while ((m = re.exec(text))) {
    // a call inside the argument (getAttribute('data-i18n')) and a comparison (dir==='up') name no key
    const expr = m[1].replace(/[\w.]+\([^()]*\)/g, '').replace(/[!=]==?\s*('[^']*'|"[^"]*")/g, '').replace(/('[^']*'|"[^"]*")\s*[!=]==?/g, '');
    const literals = expr.match(/'([^'\\]*)'|"([^"\\]*)"/g) || [];
    literals.map(l => l.slice(1, -1)).filter(k => k && !k.endsWith('.') && !k.startsWith('.') && !/^\s/.test(k)).forEach(k => keys.add(k));
  }
  return keys;
}
function attrKeys(text) {
  const keys = new Set();
  const re = /data-i18n(?:-title|-placeholder|-aria)?="([^"]+)"/g;
  let m;
  while ((m = re.exec(text))) keys.add(m[1]);
  return keys;
}
function expect(prefix, keys, where) {
  keys.forEach(k => {
    checked++;
    if (!(prefix + k in en)) fail(where + ': key ' + prefix + k + ' is missing from Messages_en.properties');
    if (!(prefix + k in fr)) fail(where + ': key ' + prefix + k + ' is missing from Messages_fr.properties');
  });
}
function read(file) { return fs.readFileSync(file, 'utf8'); }

// scripts and pages: tr('key') and data-i18n="key"
const scripts = [
  ['journey.js.', path.join(ui, 'journey.js')],
  ['directLineage.js.', path.join(ui, 'direct-lineage.js')],
  ['lineage.js.', path.join(ui, 'lineage.js')],
  ['glossary.js.', path.join(ui, 'glossary.js')],
  ['radial.js.', path.join(www, 'jscripts', 'catalog', 'radial-lineage.js')],
  ['attribute.js.', path.join(www, 'jscripts', 'catalog', 'attribute-lineage.js')],
  ['preview.js.', path.join(ui, 'preview.js')],
  ['model.js.', path.join(ui, 'source-model.js')],
];
scripts.forEach(([prefix, file]) => expect(prefix, trKeys(read(file), 'tr'), path.basename(file)));
expect('radial.js.', attrKeys(read(path.join(www, 'radial-lineage.html'))), 'radial-lineage.html');
expect('attribute.js.', attrKeys(read(path.join(www, 'attribute-lineage.html'))), 'attribute-lineage.html');

// keys built at run time
expect('glossary.js.', ['status.APPROVED', 'status.DRAFT', 'status.DEPRECATED'], 'glossary.js (status)');
expect('journey.js.', ['col.from', 'col.to', 'col.origin', 'col.job', 'col.transformation', 'col.annotation'], 'journey.js (table)');
expect('attribute.js.', ['count.mapping', 'count.column', 'count.system', 'count.attribute', 'count.columnMapping', 'count.lessLinked'], 'attribute-lineage.js (counts)');
expect('radial.js.', ['origin.DECLARED', 'origin.OPENLINEAGE', 'origin.PLATFORM', 'origin.MIXED', 'origin.UNKNOWN'], 'radial-lineage.js (origins)');

const REASONS = ['SHOWN', 'UNCLASSIFIED', 'CONFIDENTIAL', 'RESTRICTED', 'PERSONAL_DATA', 'SENSITIVE_TAG', 'UNKNOWN_TAG', 'PENDING_REVIEW', 'TABLE_PROTECTED', 'NOT_A_VALUE'];
expect('preview.js.', REASONS.map(r => 'reason.' + r).concat(['reason.SOURCE'], REASONS.filter(r => r !== 'SHOWN').map(r => 'todo.' + r),
  ['NO_CONNECTION', 'SOURCE_INACTIVE', 'NO_COLUMNS', 'TABLE_HIDDEN', 'NOT_A_TABLE'].map(p => 'problem.' + p),
  ['remoteReserved', 'noneShown', 'loadingPlan', 'load', 'refresh', 'origin.local', 'origin.remote', 'rows.first', 'rows.all', 'masked.show', 'masked.hide', 'view.table', 'view.record',
    'denied', 'expired', 'unavailable']), 'preview.js (built keys)');
expect('model.js.', ['TABLE', 'VIEW', 'MATERIALIZED_VIEW', 'TOPIC', 'FILE', 'DASHBOARD', 'REPORT', 'MODEL', 'SEMANTIC_MODEL', 'DATAFLOW', 'API', 'OTHER'].map(k => 'kind.' + k)
  .concat(['rel.DECLARED', 'rel.NAMED', 'sens.PUBLIC', 'sens.INTERNAL', 'sens.CONFIDENTIAL', 'sens.RESTRICTED', 'sens.none', 'more', 'moreCut', 'less', 'noMatch', 'noTables',
    'denied', 'expired', 'unavailable']), 'source-model.js (built keys)');

// Java screens: the helper each one reads its texts through
const screens = [
  ['home.', path.join(java, 'ebx', 'ui', 'CatalogHomeUserService.java'), ['t.apply', 'text']],
  ['home.', path.join(java, 'ebx', 'ui', 'CatalogHomeData.java'), ['text']],
  ['journey.', path.join(java, 'ebx', 'ui', 'LineageJourneyPane.java'), ['t']],
  ['bulk.', path.join(java, 'ebx', 'ui', 'BulkGovernanceUserService.java'), ['t']],
  ['bulk.err.', path.join(java, 'ebx', 'ui', 'BulkGovernanceRequestBuilder.java'), ['refuse.apply']],
  ['glossaryEdit.', path.join(java, 'ebx', 'ui', 'GlossaryEditUserService.java'), ['this.t']],
  ['', path.join(java, 'rest', 'CatalogResource.java'), ['this.t']],
  ['', path.join(java, 'ebx', 'ui', 'TagReviewUserService.java'), ['this.message', 'this.text']],
  ['preview.', path.join(java, 'ebx', 'ui', 'DataPreviewPane.java'), ['DataPreviewPane.t']],
  ['model.', path.join(java, 'ebx', 'ui', 'SourceModelPane.java'), ['SourceModelPane.t']],
  ['policyAssoc.', path.join(java, 'ebx', 'ui', 'PolicyAssociationsPane.java'), ['PolicyAssociationsPane.text']],
];
screens.forEach(([prefix, file, helpers]) => {
  const text = read(file).replace(/\blocale\s*,\s*/g, '');
  helpers.forEach(h => expect(prefix, trKeys(text, h.replace('.', '\\.')), path.basename(file) + ' ' + h + '()'));
});
expect('home.', ['metric.Asset', 'metric.DataProduct', 'metric.GlossaryTerm', 'metric.Source', 'metric.Alert', 'metric.TagSuggestion',
  'scan.OK', 'scan.PARTIAL', 'scan.ERROR', 'scan.NEVER', 'scan.INACTIVE', 'scan.UNKNOWN', 'scope.BOUNDED', 'scope.COUNTED', 'scope.UNAVAILABLE', 'scope.AVAILABLE',
  'trusted.title', 'trusted.help', 'recent.title', 'recent.help', 'scans.title', 'scans.help'], 'home (built keys)');
expect('', ['workflow.accessRequest', 'workflow.accessRequestLabel', 'workflow.tagReview', 'workflow.onBehalf', 'workflow.nobody', 'rights.refusal', 'rights.route', 'help.link'], 'work items, refusals and the help link');

if (checked < 300) fail('only ' + checked + ' keys checked: the scan no longer finds the calls');
if (failures) { console.error(failures + ' check(s) failed'); process.exit(1); }
console.log('PASS: message coverage (' + checked + ' keys asked by scripts, pages and screens exist in English and French)');
