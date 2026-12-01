/* dq9: catalog search (query language, saved searches) and personal dashboard. No dialogs: messages show in the page.
   Second review of #18: no text of its own. CatalogFindUserService hands ftFindInit the texts (bundle keys find.js.*, in the reader's
   language) and the language its numbers are written in. */
(function () {
  var API = '/ebx-data-catalog/rest/v1';
  var L = {}, LANG;
  // a text by its key; {0}, {1}... are replaced by the arguments that follow (a pattern with arguments reads '' as one apostrophe)
  function tr(k) {
    var s = L[k], a = arguments;
    if (s == null) return k;
    if (!/\{\d+\}/.test(s)) return s;
    return s.replace(/''/g, "'").replace(/\{(\d+)\}/g, function (m, i) { return a[+i + 1] === undefined ? m : String(a[+i + 1]); });
  }
  // a number as the reader's language writes it; digits = the number of decimals, when given
  function num(v, digits) {
    var n = Number(v);
    if (v == null || v === '' || !isFinite(n)) return String(v == null ? '' : v);
    try { return n.toLocaleString(LANG, digits == null ? undefined : {minimumFractionDigits: digits, maximumFractionDigits: digits}); }
    catch (e) { return digits == null ? String(n) : n.toFixed(digits); }
  }
  function el(id) { return document.getElementById(id); }
  function esc(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) { return {'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]; }); }
  function call(method, path, body) {
    var o = {method: method, headers: {'Accept': 'application/json'}, credentials: 'same-origin'};
    if (body) { o.headers['Content-Type'] = 'application/json'; o.body = JSON.stringify(body); }
    return fetch(API + path, o).then(function (r) {
      if (r.status === 204) return {};
      return r.text().then(function (t) { var j = {}; try { j = t ? JSON.parse(t) : {}; } catch (e) { j = {error: t}; } if (!r.ok) throw new Error(j.error || tr('httpError', r.status)); return j; });
    });
  }
  function say(id, text, bad) { var m = el(id); if (m) { m.textContent = text || ''; m.className = 'ftf-msg' + (bad ? ' bad' : ''); } }
  // a result opens inside the perspective the page is shown in, like the record links of the other screens
  function here(u) { var m; try { m = /\/ui\/custom\/([^\/]+)\//.exec(window.top.location.pathname); } catch (e) { m = null; } return m && u ? String(u).split('/ui/advanced/data/').join('/ui/custom/' + m[1] + '/data/') : u; }
  function chip(t, cls) { return t ? '<span class="ftf-chip ' + (cls || '') + '">' + esc(t) + '</span>' : ''; }
  function rowHtml(r) {
    return '<tr><td><a href="' + esc(here(r.url)) + '" target="_top">' + esc(r.name) + '</a><div class="ftf-sub">' + esc(r.qualifiedName) + '</div></td>' +
      // the name of a code in the reader's language when the server sends it (kindLabel, sensitivityLabel), the stored code otherwise
      '<td>' + esc(r.kindLabel || r.kind) + '</td><td>' + esc(r.domain) + '</td><td>' + esc(r.source) + '</td><td>' + esc(r.owner) + '</td>' +
      '<td>' + chip(r.sensitivityLabel || r.sensitivity) + '</td><td>' + (r.certified ? chip(tr('certified'), 'ok') : '') + (r.approval === 'PENDING' ? chip(tr('waitingApproval'), 'warn') : '') + '</td>' +
      '<td class="num">' + (r.trust == null ? '' : esc(r.trust)) + '</td><td class="num">' + (r.dq == null ? '' : esc(tr('percent', num(r.dq, 1)))) + '</td></tr>';
  }
  function table(rows) {
    if (!rows || !rows.length) return '<p class="ftf-sub">' + esc(tr('nothingFound')) + '</p>';
    var heads = [tr('col.asset'), tr('col.kind'), tr('col.domain'), tr('col.source'), tr('col.owner'), tr('col.classification'), '', tr('col.trust'), tr('col.quality')];
    return '<table class="ftf-t"><thead><tr>' + heads.map(function (h) { return '<th>' + esc(h) + '</th>'; }).join('') + '</tr></thead><tbody>' +
      rows.map(rowHtml).join('') + '</tbody></table>';
  }

  // ---- search page
  function runSearch() {
    var q = el('ftfQ').value;
    say('ftfMsg', tr('searching'));
    call('GET', '/search?limit=500&q=' + encodeURIComponent(q)).then(function (j) {
      say('ftfMsg', (j.total > j.shown ? tr('resultCut', num(j.total), num(j.examined), num(j.shown)) : tr('result', num(j.total), num(j.examined))) +
        (j.warnings && j.warnings.length ? ' ' + j.warnings.join('. ') + '.' : ''));
      el('ftfOut').innerHTML = table(j.results);
    }).catch(function (e) { say('ftfMsg', e.message, true); });
  }
  function loadSaved() {
    call('GET', '/searches').then(function (list) {
      el('ftfSaved').innerHTML = list.length ? list.map(function (s) {
        return '<li><a href="#" data-q="' + esc(s.query) + '">' + esc(s.name) + '</a> <code>' + esc(s.query) + '</code>' + (s.shared ? ' ' + chip(tr('shared')) : '') +
          (s.mine ? ' <a href="#" class="ftf-del" data-id="' + esc(s.id) + '">' + esc(tr('remove')) + '</a>' : '') + '</li>';
      }).join('') : '<li class="ftf-sub">' + esc(tr('noSaved')) + '</li>';
    }).catch(function (e) { el('ftfSaved').innerHTML = '<li class="ftf-sub">' + esc(e.message) + '</li>'; });
  }
  function saveSearch() {
    var name = el('ftfName').value.trim(), q = el('ftfQ').value.trim();
    if (!name || !q) { say('ftfMsg', tr('saveNeeds'), true); return; }
    call('POST', '/searches', {name: name, query: q, shared: el('ftfShared').checked}).then(function () { say('ftfMsg', tr('saved', name)); el('ftfName').value = ''; loadSaved(); })
      .catch(function (e) { say('ftfMsg', e.message, true); });
  }

  // ---- dashboard page
  function widgetHtml(w) {
    var body = '';
    if (w.missing) body = '<p class="ftf-sub">' + esc(w.note) + '</p>';
    else if (w.kind === 'PENDING') body = '<ul class="ftf-list">' + (w.items || []).map(function (i) { return '<li><b>' + esc(num(i.count)) + '</b> ' + esc(i.label) + '</li>'; }).join('') + '</ul>';
    else if (w.kind === 'COUNT') body = '<div class="ftf-big">' + esc(num(w.count)) + '</div><div class="ftf-sub"><code>' + esc(w.query) + '</code></div>';
    else if (w.kind === 'LIST') body = '<div class="ftf-sub">' + esc(tr('count', num(w.count))) + ' · <code>' + esc(w.query) + '</code></div>' + table(w.results);
    else if (w.breakdown) {
      var keys = Object.keys(w.breakdown), max = 1;
      keys.forEach(function (k) { max = Math.max(max, w.breakdown[k]); });
      body = keys.map(function (k) {
        // the label is cut to its column by the style sheet: its whole text is the tooltip
        return '<div class="ftf-bar"><span class="l" title="' + esc(k) + '">' + esc(k) + '</span><span class="b"><i style="width:' + Math.round(100 * w.breakdown[k] / max) + '%"></i></span><span class="n">' + esc(num(w.breakdown[k])) + '</span></div>';
      }).join('') || '<p class="ftf-sub">' + esc(tr('nothingToShow')) + '</p>';
    }
    return '<section class="ftf-w w' + esc(w.width || '1') + '"><header><h3>' + esc(w.title) + '</h3>' +
      (w.id ? '<a href="#" class="ftf-wdel" data-id="' + esc(w.id) + '">' + esc(tr('remove')) + '</a>' : '') + '</header>' + body + '</section>';
  }
  function loadDashboard() {
    call('GET', '/dashboard').then(function (j) {
      el('ftfDash').innerHTML = (j.widgets || []).map(widgetHtml).join('');
      say('ftfMsg', j.starter ? tr('starter') : '');
    }).catch(function (e) { say('ftfMsg', e.message, true); });
    call('GET', '/searches').then(function (list) {
      el('ftfWSearch').innerHTML = '<option value="">' + esc(tr('pickSearch')) + '</option>' + list.map(function (s) { return '<option value="' + esc(s.id) + '">' + esc(s.name) + '</option>'; }).join('');
    });
  }
  function addWidget() {
    var b = {title: el('ftfWTitle').value.trim(), kind: el('ftfWKind').value, search: el('ftfWSearch').value, breakdownBy: el('ftfWBy').value, width: el('ftfWWidth').value};
    call('POST', '/dashboard/widgets', b).then(function () { el('ftfWTitle').value = ''; loadDashboard(); }).catch(function (e) { say('ftfMsg', e.message, true); });
  }

  document.addEventListener('click', function (ev) {
    var t = ev.target;
    if (t.matches && t.matches('[data-q]')) { ev.preventDefault(); el('ftfQ').value = t.getAttribute('data-q'); runSearch(); }
    else if (t.matches && t.matches('.ftf-del')) { ev.preventDefault(); call('DELETE', '/searches/' + encodeURIComponent(t.getAttribute('data-id'))).then(loadSaved); }
    else if (t.matches && t.matches('.ftf-wdel')) { ev.preventDefault(); call('DELETE', '/dashboard/widgets/' + encodeURIComponent(t.getAttribute('data-id'))).then(loadDashboard); }
    else if (t.id === 'ftfGo') { ev.preventDefault(); runSearch(); }
    else if (t.id === 'ftfSave') { ev.preventDefault(); saveSearch(); }
    else if (t.id === 'ftfWAdd') { ev.preventDefault(); addWidget(); }
  });
  // Enter inside the page never submits the form EBX wraps the service in (the page would reload and lose what was typed): it runs the
  // action of the field it was pressed in, and does nothing in a list or a check box
  document.addEventListener('keydown', function (ev) {
    var t = ev.target;
    if (ev.key !== 'Enter' || !t || !t.closest || !t.closest('.ftf') || t.tagName === 'BUTTON' || t.tagName === 'A') return;
    ev.preventDefault();
    if (t.id === 'ftfQ') runSearch();
    else if (t.id === 'ftfName') saveSearch();
    else if (t.id === 'ftfWTitle') addWidget();
  });
  window.ftFindInit = function (mode, initial, texts, language) {
    L = texts || {};
    LANG = language || undefined;
    if (mode === 'dashboard') { loadDashboard(); return; }
    loadSaved();
    if (initial) { el('ftfQ').value = initial; runSearch(); }
  };
})();
