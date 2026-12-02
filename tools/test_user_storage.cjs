// Browser storage of the custom screens is keyed by the EBX user (user-storage.js), and nothing else touches it.
// usage: node test_user_storage.cjs <module root: ebx-data-catalog/>
const fs = require('fs'), vm = require('vm'), assert = require('assert'), path = require('path');
const module_root = process.argv[2];
const helper = fs.readFileSync(path.join(module_root, 'src/main/resources/com/on/ebx/catalog/ebx/ui/user-storage.js'), 'utf8');

class Storage {
  constructor(refuse) { this.map = {}; this.refuse = refuse; }
  get length() { if (this.refuse) throw new Error('denied'); return Object.keys(this.map).length; }
  key(i) { const k = Object.keys(this.map)[i]; return k === undefined ? null : k; }
  getItem(k) { if (this.refuse) throw new Error('denied'); return k in this.map ? this.map[k] : null; }
  setItem(k, v) { if (this.refuse) throw new Error('denied'); this.map[k] = String(v); }
  removeItem(k) { if (this.refuse) throw new Error('denied'); delete this.map[k]; }
}
function page(session, local) {
  const w = { sessionStorage: session, localStorage: local };
  w.window = w;
  vm.runInNewContext(helper, w);
  return w;
}

// --- keys carry the user, values round-trip, users do not see each other
{
  const session = new Storage(), local = new Storage(), w = page(session, local);
  const alice = w.ftdcStore('alice');
  assert.equal(alice.key('ftg', '/a/b'), 'ftg:alice:/a/b');
  assert.equal(alice.key('ftcxView'), 'ftcxView:alice');
  alice.set('session', 'ftg', '/a/b', { q: 'secret' });
  alice.set('local', 'ftcxView', '', 'list');
  assert.deepEqual(JSON.parse(JSON.stringify(alice.get('session', 'ftg', '/a/b'))), { q: 'secret' });
  assert.equal(alice.get('local', 'ftcxView'), 'list');
  assert.deepEqual(Object.keys(session.map), ['ftg:alice:/a/b']);
  assert.deepEqual(Object.keys(local.map), ['ftcxView:alice']);

  // the next user who logs in in the same tab / browser: opening deletes alice's keys, and nothing of hers is read
  const bob = w.ftdcStore('bob');
  assert.equal(bob.get('session', 'ftg', '/a/b'), null, "bob does not read alice's search");
  assert.equal(bob.get('local', 'ftcxView'), null, "bob does not read alice's view");
  assert.deepEqual(Object.keys(session.map), [], "alice's session keys are deleted when bob opens a screen");
  assert.deepEqual(Object.keys(local.map), [], "alice's local keys are deleted when bob opens a screen");
}

// --- the old, user-less names are deleted; other applications' keys are not
{
  const session = new Storage(), local = new Storage();
  session.map = { ftdcOrigin: '{"id":"x","url":"/ebx-ui/"}', ftcxFilter: '{"source":"S"}', ftServiceReturn: '{"url":"/ebx-ui/"}', 'ftg:/ebx-ui/ui/custom/p/action/1': '{"q":"old"}', unrelated: 'kept', 'ftgx': 'kept too' };
  local.map = { ftcxView: 'list', ftcxMoreOpen: '1', ftcxRail: '0', theme: 'dark' };
  const w = page(session, local);
  w.ftdcStore('alice');
  assert.deepEqual(Object.keys(session.map).sort(), ['ftgx', 'unrelated']);
  assert.deepEqual(Object.keys(local.map), ['theme']);
}

// --- the user id is encoded: no id can reach another user's keys
{
  const session = new Storage(), local = new Storage(), w = page(session, local);
  w.ftdcStore('a').set('session', 'ftg', 'p', 1);
  assert.equal(Object.keys(session.map).length, 1, 'a keeps its key when a opens again');
  w.ftdcStore('a');
  assert.equal(Object.keys(session.map).length, 1);
  w.ftdcStore('ab');
  assert.equal(Object.keys(session.map).length, 0, "'ab' is not 'a'");
  w.ftdcStore('a:b').set('session', 'ftg', 'p', 2);
  assert.deepEqual(Object.keys(session.map), ['ftg:a%3Ab:p']);
  w.ftdcStore('a');
  assert.equal(Object.keys(session.map).length, 0, "'a' is not 'a:b'");
  // two keys of the same user under one prefix (different pages) both stay
  const u = w.ftdcStore('u@x.org');
  u.set('session', 'ftg', '/one', 1); u.set('session', 'ftg', '/two', 2);
  w.ftdcStore('u@x.org');
  assert.equal(Object.keys(session.map).length, 2);
  assert.equal(Object.keys(session.map)[0], 'ftg:u%40x.org:/one');
}

// --- a value handed over from one page to another is read, then deleted at once
{
  const session = new Storage(), local = new Storage(), w = page(session, local);
  const alice = w.ftdcStore('alice');
  alice.set('session', 'ftcxFilter', '', { source: 'S1' });
  assert.equal(alice.take('session', 'ftcxFilter').source, 'S1');
  assert.equal(Object.keys(session.map).length, 0, 'taken: gone');
  assert.equal(alice.take('session', 'ftcxFilter'), null, 'taken twice: nothing');
  // an unreadable value is deleted too
  session.map['ftcxFilter:alice'] = '{not json';
  assert.equal(alice.take('session', 'ftcxFilter'), null);
  assert.equal(Object.keys(session.map).length, 0, 'an unreadable hand-over is deleted as well');
  // another user's hand-over is never taken
  session.map['ftcxFilter:bob'] = '{"source":"B"}';
  assert.equal(alice.take('session', 'ftcxFilter'), null);
}

// --- no user (a session without a login): still keyed, never "undefined" or "null"
{
  const session = new Storage(), local = new Storage(), w = page(session, local);
  for (const u of [undefined, null, '']) assert.equal(w.ftdcStore(u).key('ftg', 'p'), 'ftg::p');
}

// --- storage refused (private window, blocked site data): never throws, the page just keeps no state
{
  const w = page(new Storage(true), new Storage(true));
  const s = w.ftdcStore('alice');
  s.set('session', 'ftg', 'p', 1);
  assert.equal(s.get('session', 'ftg', 'p'), null);
  assert.equal(s.take('local', 'ftcxView'), null);
  s.remove('session', 'ftg', 'p');
  const none = page(undefined, undefined);
  none.ftdcStore('alice').set('session', 'ftg', 'p', 1);
}

// --- a page that includes the helper twice keeps one definition
{
  const w = page(new Storage(), new Storage());
  const first = w.ftdcStore;
  vm.runInNewContext(helper, w);
  assert.equal(w.ftdcStore, first);
}

// --- the registry covers every prefix the module's screens use
{
  const w = page(new Storage(), new Storage());
  const wanted = ['ftdcOrigin', 'ftcxFilter', 'ftServiceReturn', 'ftcxView', 'ftcxMoreOpen', 'ftcxRail', 'ftg', 'ftErdPos', 'ftswOl'];
  assert.deepEqual(Array.from(w.ftdcStore.PREFIXES).sort(), wanted.slice().sort());
}

// --- nothing in the module touches the browser's storage but the helper: sources, scripts and pages are scanned
{
  const roots = [path.join(module_root, 'src/main')];
  const files = [];
  (function walk(d) {
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) walk(p);
      else if (/\.(java|js|html|htm|jsp|xml)$/.test(e.name)) files.push(p);
    }
  })(roots[0]);
  assert(files.length > 50, 'the scan found the module sources');
  const raw = /\b(sessionStorage|localStorage)\s*(\.|\[)\s*(getItem|setItem|removeItem|clear|key|length|['"])|\bindexedDB\b|\bdocument\.cookie\b|\bwindow\.name\s*=|\bcookieStore\b/;
  const offenders = [];
  for (const f of files) {
    if (path.basename(f) === 'user-storage.js') continue;
    fs.readFileSync(f, 'utf8').split('\n').forEach((line, i) => { if (raw.test(line)) offenders.push(path.relative(module_root, f) + ':' + (i + 1)); });
  }
  assert.deepEqual(offenders, [], 'browser storage used outside ftdcStore (key it by the EBX user): ' + offenders.join(', '));
  // and every script that builds a store takes the user from the server, never from the page
  const withStore = files.filter(f => /ftdcStore\(/.test(fs.readFileSync(f, 'utf8')) && !/user-storage\.js$/.test(f));
  for (const f of withStore) {
    const text = fs.readFileSync(f, 'utf8');
    assert(!/ftdcStore\(\s*(window|document|location|top)/.test(text), f + ': the user id comes from the server');
  }
}
console.log('PASS: browser storage keyed by the EBX user (isolation, purge of other users and old names, hand-over taken once, refused storage, no raw access in the module)');
