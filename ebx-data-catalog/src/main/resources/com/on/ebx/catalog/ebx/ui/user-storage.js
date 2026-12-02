/*
 * Browser storage of the catalog's custom screens, keyed by the EBX user (rule: browser storage in a custom EBX screen).
 * sessionStorage belongs to the browser TAB and survives an EBX logout; localStorage is shared by every tab and survives the
 * browser. A key without the user hands one user's search, filters or "where I came from" to the next one who logs in in
 * the same tab or browser. Every key the module writes is therefore  <prefix>:<encoded user id>[:<extra>]  and
 * ftdcStore(user) is the only way to read or write one (tools/test_user_storage.cjs refuses any other access).
 *
 *   var S = ftdcStore('alice');            // also deletes, in both storages, the keys of the module's prefixes that
 *                                           // belong to another user (or are the old, user-less names)
 *   S.set('session', 'ftg', '/path', {q: 'x'});  S.get('session', 'ftg', '/path');  S.remove(...)
 *   S.take('session', 'ftcxFilter');       // a value handed from one page to another: read, then deleted at once
 *   S.file('put', 'ftswOl', '', {at: Date.now(), ...}).then(...)   // a value too large for the two storages (a file the
 *                                           // user chose), in IndexedDB; 'get' and 'delete' too. Each call first deletes the
 *                                           // entries of another user and those older than a day (their 'at').
 *
 * The user id comes from the server ({@code Session.getUserReference().getUserId()}), written into the page; the prefixes are
 * the registry below. Idempotent: a page that includes this text twice keeps the first definition.
 */
(function (g) {
  'use strict';
  if (g.ftdcStore) return;
  // every prefix the module uses; a new screen adds its own here, and its keys are purged like the others
  var PREFIXES = ['ftdcOrigin', 'ftcxFilter', 'ftServiceReturn', 'ftcxView', 'ftcxMoreOpen', 'ftcxRail', 'ftg', 'ftErdPos', 'ftswOl'];
  // 2026-12-02: the IndexedDB entries (S.file): kept a day at most
  var FILE_DB = 'ftdcFiles', FILE_KEEP_MS = 24 * 3600 * 1000;
  function area(kind) {
    try { return kind === 'local' ? g.localStorage : g.sessionStorage; } catch (e) { return null; }
  }
  function store(user) {
    var id = encodeURIComponent(user == null ? '' : String(user));
    function key(prefix, extra) { return prefix + ':' + id + (extra ? ':' + extra : ''); }
    function mine(prefix, k) { var own = prefix + ':' + id; return k === own || k.indexOf(own + ':') === 0; }
    function get(kind, prefix, extra) {
      try {
        var text = area(kind).getItem(key(prefix, extra));
        return text == null ? null : JSON.parse(text);
      } catch (e) { return null; }
    }
    function set(kind, prefix, extra, value) {
      try { area(kind).setItem(key(prefix, extra), JSON.stringify(value)); } catch (e) { /* private mode, quota */ }
    }
    function remove(kind, prefix, extra) {
      try { area(kind).removeItem(key(prefix, extra)); } catch (e) { /* private mode */ }
    }
    // a value handed from one page to another: read, then gone, whatever it held
    function take(kind, prefix, extra) {
      var value = get(kind, prefix, extra);
      remove(kind, prefix, extra);
      return value;
    }
    // the keys of these prefixes that are not this user's: another user's, or the names written before the rule
    function purge(prefixes) {
      ['session', 'local'].forEach(function (kind) {
        var a = area(kind);
        if (!a) return;
        try {
          var doomed = [];
          for (var i = 0; i < a.length; i++) {
            var k = a.key(i);
            if (!k) continue;
            for (var j = 0; j < prefixes.length; j++) {
              var p = prefixes[j];
              if (k === p || (k.indexOf(p + ':') === 0 && !mine(p, k))) { doomed.push(k); break; }
            }
          }
          doomed.forEach(function (k) { a.removeItem(k); });
        } catch (e) { /* storage refused: nothing to purge */ }
      });
    }
    // a value too large for sessionStorage (a file the user chose, kept from one page to the next); a Promise
    function file(mode, prefix, extra, value) {
      return new Promise(function (resolve, reject) {
        var idb = null;
        try { idb = g.indexedDB; } catch (e) { idb = null; }
        if (!idb) { reject(new Error('IndexedDB is not available')); return; }
        var open;
        try { open = idb.open(FILE_DB, 1); } catch (e) { reject(e); return; }
        open.onupgradeneeded = function () { open.result.createObjectStore('files'); };
        open.onerror = function () { reject(open.error); };
        open.onsuccess = function () {
          var db = open.result, out, tx = db.transaction('files', 'readwrite'), files = tx.objectStore('files');
          tx.oncomplete = function () { db.close(); resolve(out); };
          tx.onerror = function () { db.close(); reject(tx.error); };
          tx.onabort = function () { db.close(); reject(tx.error); };
          var k = key(prefix, extra), cursor = files.openCursor();
          cursor.onsuccess = function () {
            var c = cursor.result;
            if (c) {
              var name = String(c.key), v = c.value;
              var foreign = !PREFIXES.some(function (p) { return mine(p, name); });
              if (foreign || !v || !v.at || Date.now() - v.at > FILE_KEEP_MS) c['delete']();
              c['continue']();
              return;
            }
            // the purge is over: the request itself, in the same transaction
            var r = mode === 'put' ? files.put(value, k) : mode === 'delete' ? files['delete'](k) : files.get(k);
            r.onsuccess = function () { out = mode === 'get' ? r.result : undefined; };
          };
        };
      });
    }
    purge(PREFIXES);
    return { user: id, key: key, get: get, set: set, remove: remove, take: take, purge: purge, file: file };
  }
  store.PREFIXES = PREFIXES;
  g.ftdcStore = store;
})(typeof window !== 'undefined' ? window : this);
