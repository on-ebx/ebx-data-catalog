/*
 * The source wizard (SourceWizardPage, 2026-12-01): four steps shown one at a time; choosing a connection card fills the
 * description (name, identifier, platform) as long as the user has not typed them; the scope field follows the platform;
 * the review lists the flows the catalog will most likely create. Nothing here is trusted by the server:
 * SourceWizard.problems replays every rule when the form is posted.
 */
(function () {
  'use strict';

  // ---------------------------------------------------------------- where the wizard was opened from
  function storeOf(root) { return ftdcStore(root.dataset.user || ''); }
  function originOf(root) {
    var stored = storeOf(root).get('session', root.dataset.originKey);
    var url = stored && stored.id === root.dataset.origin && stored.url ? stored.url : '';
    if (url) {
      try {
        var target = new URL(url, window.top.location.origin);
        if (target.origin !== window.top.location.origin || target.pathname.indexOf('/ebx-ui/') !== 0) url = '';
      } catch (e) { url = ''; }
    }
    return url;
  }
  function remember(root, id, url) { storeOf(root).set('session', root.dataset.originKey, '', { id: id, url: url }); }
  function scoped(href) {
    var m = /\/ui\/custom\/([^\/]+)\//.exec(window.top.location.pathname);
    return m ? href.split('/ui/advanced/data/').join('/ui/custom/' + m[1] + '/data/') : href;
  }

  // ---------------------------------------------------------------- an OpenLineage file (2026-12-02)
  // The file is read here, never posted with the form: the wizard keeps it in this browser (IndexedDB, keyed by the user)
  // until the source exists, then the page that follows posts it to POST /rest/v1/openlineage in batches. That route checks
  // the caller's rights and attaches every dataset of the source's namespace to the source.
  var OL_MAX_BYTES = 200 * 1024 * 1024, OL_BATCH_EVENTS = 500, OL_BATCH_CHARS = 8 * 1024 * 1024, OL_KEEP_MS = 24 * 3600 * 1000;
  function fillText(text) { var args = arguments; return String(text || '').replace(/\{(\d+)\}/g, function (_, i) { var v = args[parseInt(i, 10) + 1]; return v === undefined ? '' : v; }); }
  function olParse(text) {
    var trimmed = String(text || '').replace(/^﻿/, '').trim();
    if (!trimmed) return [];
    try {
      var body = JSON.parse(trimmed);
      if (Array.isArray(body)) return body;
      if (body && Array.isArray(body.events)) return body.events;
      return [body];
    } catch (whole) {
      // one event per line (NDJSON, what most emitters write to a file)
      return trimmed.split(/\r?\n/).filter(function (l) { return l.trim(); }).map(function (l, i) {
        try { return JSON.parse(l); } catch (e) { var err = new Error('line ' + (i + 1)); err.line = i + 1; throw err; }
      });
    }
  }
  function olSummary(events) {
    var jobs = {}, datasets = {}, byNs = {}, runs = 0, declarations = 0, usable = 0, columns = 0;
    events.forEach(function (e) {
      if (!e || typeof e !== 'object' || !e.job) return;
      usable++;
      if (e.run) runs++; else declarations++;
      jobs[(e.job.namespace || '') + '/' + (e.job.name || '')] = 1;
      [].concat(e.inputs || [], e.outputs || []).forEach(function (d) {
        if (!d || !d.name) return;
        var ns = d.namespace || '', key = ns + '\u0000' + d.name, fields = d.facets && d.facets.schema && d.facets.schema.fields;
        var n = Array.isArray(fields) ? fields.length : 0;
        if (!(key in datasets)) { datasets[key] = 0; byNs[ns] = (byNs[ns] || 0) + 1; }
        if (n > datasets[key]) datasets[key] = n;
      });
    });
    Object.keys(datasets).forEach(function (k) { columns += datasets[k]; });
    var namespaces = Object.keys(byNs).sort(function (a, b) { return byNs[b] - byNs[a] || (a < b ? -1 : 1); });
    return { events: events.length, usable: usable, runs: runs, declarations: declarations, jobs: Object.keys(jobs).length,
      datasets: Object.keys(datasets).length, columns: columns, namespaces: namespaces, byNs: byNs };
  }
  function olRead(file, T) {
    return new Promise(function (resolve, reject) {
      if (!file) { reject(new Error(T['ol.chooseFile'])); return; }
      if (file.size > OL_MAX_BYTES) { reject(new Error(fillText(T['ol.tooBig'], Math.round(OL_MAX_BYTES / 1048576)))); return; }
      var reader = new FileReader();
      reader.onerror = function () { reject(new Error(fillText(T['ol.unreadable'], file.name, String(reader.error && reader.error.name || 'read error')))); };
      reader.onload = function () {
        var events;
        try { events = olParse(reader.result); } catch (e) { reject(new Error(fillText(T['ol.unreadable'], file.name, e.message))); return; }
        var summary = olSummary(events);
        if (!summary.usable) { reject(new Error(fillText(T['ol.empty'], file.name))); return; }
        resolve({ name: file.name, size: file.size, events: events, summary: summary });
      };
      reader.readAsText(file);
    });
  }
  function olSummaryNode(ol, T, namespace) {
    var box = document.createElement('div'), s = ol.summary;
    var p = document.createElement('p');
    p.textContent = fillText(T['ol.summary'], ol.name, s.usable, s.jobs, s.datasets, s.namespaces.length, s.columns);
    box.appendChild(p);
    var kinds = document.createElement('p');
    kinds.className = 'ftpw-hint';
    kinds.textContent = fillText(T['ol.runs'], s.runs) + ' · ' + fillText(T['ol.declarations'], s.declarations);
    box.appendChild(kinds);
    var ul = document.createElement('ul');
    ul.className = 'ftsw-ol-list';
    s.namespaces.forEach(function (ns) {
      var li = document.createElement('li');
      li.textContent = fillText(T['ol.namespaceRow'], ns || '(?)', s.byNs[ns]);
      if (namespace && ns === namespace) li.className = 'on';
      ul.appendChild(li);
    });
    box.appendChild(ul);
    return box;
  }
  // the file waits in IndexedDB through the shared helper, keyed by the EBX user and dropped after a day (user-storage.js)
  function olStore(mode, user, value) { return ftdcStore(user || '').file(mode, 'ftswOl', '', value); }
  function olBatches(events) {
    var out = [], current = [], chars = 0;
    events.forEach(function (e) {
      var n = JSON.stringify(e).length;
      if (current.length && (current.length >= OL_BATCH_EVENTS || chars + n > OL_BATCH_CHARS)) { out.push(current); current = []; chars = 0; }
      current.push(e);
      chars += n + 1;
    });
    if (current.length) out.push(current);
    return out;
  }
  /** Posts the events, batch after batch; resolves with the summed report, rejects with {status, text, report} on the first refusal. */
  function olImport(uri, events, onProgress) {
    var batches = olBatches(events), total = { events: 0, runs: 0, declarations: 0, jobs: 0, edges: 0, assetsCreated: 0, columnsCreated: 0, sourcesCreated: 0,
      assetsDocumented: 0, ownersSet: 0, errors: [], details: [] }, sent = 0;
    function add(report) {
      Object.keys(total).forEach(function (k) {
        if (Array.isArray(total[k])) total[k] = total[k].concat(report[k] || []);
        else total[k] += report[k] || 0;
      });
    }
    function next(i) {
      if (i >= batches.length) return Promise.resolve(total);
      onProgress(sent, events.length);
      return fetch(uri, { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'ebx-catalog-client' },
        body: JSON.stringify(batches[i]) }).then(function (r) {
        return r.text().then(function (text) {
          var report = null;
          try { report = JSON.parse(text); } catch (e) { report = null; }
          if ((r.status === 200 || r.status === 207) && report) {
            add(report);
            sent += batches[i].length;
            return next(i + 1);
          }
          var message = report && (report.error || report.message) ? report.error || report.message : text.replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 300);
          throw { status: r.status, text: message, report: total, sent: sent };
        });
      });
    }
    return next(0);
  }

  function hideBar() { ['ftswSubmit', 'ftswReloadSubmit'].forEach(function (id) { var b = document.getElementById(id); if (b) b.style.display = 'none'; }); }

  // ---------------------------------------------------------------- the page shown once the source exists
  var done = document.getElementById('ftswDone');
  if (done) {
    var back = originOf(done) || done.dataset.explorer;
    var open = document.getElementById('ftswOpen'), toExplorer = document.getElementById('ftswToExplorer'), again = document.getElementById('ftswAgain');
    if (back && toExplorer) toExplorer.setAttribute('href', back);
    if (open) open.addEventListener('click', function () { if (back) remember(done, done.dataset.recordOrigin, back); });
    if (again) again.addEventListener('click', function () { if (back) remember(done, done.dataset.origin, back); });
    var importBox = document.getElementById('ftswImport');
    if (importBox) doneImport(importBox, done.dataset.user || '');
    hideBar();
    return;
  }

  function doneImport(box, user) {
    var T = {};
    try { T = JSON.parse(box.dataset.messages || '{}'); } catch (e) { T = {}; }
    var status = document.getElementById('ftswImportStatus'), result = document.getElementById('ftswImportResult'), pick = document.getElementById('ftswImportPick');
    var input = document.getElementById('ftswImportPickInput'), summary = document.getElementById('ftswImportPickSummary');
    function say(text, warn) { status.textContent = text; status.classList.toggle('ftsw-warn-text', !!warn); }
    function line(text, cls) { var li = document.createElement('li'); li.textContent = text; if (cls) li.className = cls; result.appendChild(li); }
    function show(total) {
      result.textContent = '';
      result.hidden = false;
      line(total.assetsCreated || total.columnsCreated || total.edges ? fillText(T['ol.imported'], total.events, total.assetsCreated, total.columnsCreated, total.edges, total.runs, total.jobs)
        : fillText(T['ol.importedNone'], total.events), 'ok');
      if (total.assetsDocumented || total.ownersSet) line(fillText(T['ol.documented'], total.assetsDocumented) + (total.ownersSet ? ' · ' + fillText(T['ol.owners'], total.ownersSet) : ''), 'ok');
      var others = total.details.filter(function (d) { return d.indexOf('source created:') === 0; }).map(function (d) {
        // the server's line ("source created: ID for namespace NS") written in the page's language: ID (NS)
        var m = /^source created:\s*(\S+)\s+for namespace\s+(.*)$/.exec(d);
        return m ? m[1] + ' (' + m[2] + ')' : d.replace(/^source created:\s*/, '');
      });
      if (others.length) line(fillText(T['ol.otherSources'], others.length, others.slice(0, 5).join(' · ') + (others.length > 5 ? ' …' : '')), 'todo');
      line(T['ol.columnsNote'], 'hint');
      if (total.errors.length) {
        line(fillText(T['ol.errors'], total.errors.length), 'todo');
        total.errors.slice(0, 10).forEach(function (e) { line(e, 'err'); });
      }
    }
    function run(ol, fromStore) {
      pick.hidden = true;
      say(fillText(T['ol.importing'], 0, ol.events.length, ol.name));
      olImport(box.dataset.uri, ol.events, function (sent, all) { say(fillText(T['ol.importing'], sent, all, ol.name)); }).then(function (total) {
        say(fillText(T['ol.fileRow'], ol.name, ol.events.length));
        show(total);
        if (fromStore) olStore('delete', user).catch(function () { /* already gone */ });
      }, function (failure) {
        var text = failure && failure.status === 403 ? fillText(T['ol.refused'], failure.text || '') : fillText(T['ol.importFailed'], failure && failure.status ? failure.status : '', failure && failure.text ? failure.text : String(failure && failure.message || failure));
        say(text, true);
        if (failure && failure.report && failure.sent) show(failure.report);
        var again = document.createElement('button');
        again.type = 'button';
        again.className = 'ftmk-btn';
        again.textContent = T['ol.retry'];
        again.addEventListener('click', function () { again.parentNode.removeChild(again); run({ name: ol.name, events: ol.events.slice(failure && failure.sent || 0) }, fromStore); });
        status.appendChild(document.createTextNode(' '));
        status.appendChild(again);
      });
    }
    function manual(message) {
      say(message, true);
      pick.hidden = false;
      input.addEventListener('change', function () {
        summary.textContent = T['ol.reading'];
        olRead(input.files && input.files[0], T).then(function (ol) {
          summary.textContent = '';
          summary.appendChild(olSummaryNode(ol, T, box.dataset.namespace));
          run(ol, false);
        }, function (e) { summary.textContent = e.message; });
      });
    }
    olStore('get', user).then(function (pending) {
      if (pending && pending.source === box.dataset.source && Date.now() - (pending.at || 0) < OL_KEEP_MS && pending.events) run(pending, true);
      else manual(T['ol.noPending']);
    }, function () { manual(T['ol.noPending']); });
  }

  var root = document.getElementById('ftsw');
  if (!root) return;
  var T = {};
  try { T = JSON.parse(root.dataset.messages || '{}'); } catch (e) { T = {}; }
  var LAST = 4, step = parseInt(root.dataset.step, 10) || 1, reached = step, displayed = false;
  var ids = (root.dataset.ids || '').split(',').filter(Boolean);
  var origin = originOf(root) || root.dataset.explorer;

  function $(id) { return document.getElementById(id); }
  function all(selector, scope) { return Array.prototype.slice.call((scope || root).querySelectorAll(selector)); }
  function value(id) { var el = $(id); return el ? el.value.trim() : ''; }
  function fill(text) { var args = arguments; return String(text || '').replace(/\{(\d+)\}/g, function (_, i) { return args[parseInt(i, 10) + 1]; }); }
  function optionText(id) { var el = $(id); return el && el.value ? el.options[el.selectedIndex].text : ''; }
  hideBar();

  function mark(field, message) {
    var box = root.querySelector('[data-field="' + field + '"]');
    if (!box) return;
    box.classList.toggle('ftpw-bad', !!message);
    var line = field === 'connector' ? root.querySelector('.ftsw-cards-msg') : box.querySelector('.ftpw-msg');
    if (line) line.textContent = message || '';
  }

  // ---------------------------------------------------------------- 1. the connection
  var cards = all('.ftsw-card'), search = $('ftswSearch'), typeFilter = $('ftswType'), showAll = $('ftswAll');
  function chosenCard() {
    var input = root.querySelector('input[name="ftswConnector"]:checked');
    return input ? input.closest('.ftsw-card') : null;
  }
  function filterCards() {
    var words = search ? search.value.toLowerCase().split(/\s+/).filter(Boolean) : [], shown = 0;
    cards.forEach(function (c) {
      var none = c.classList.contains('ftsw-none');
      var ok = none || words.every(function (w) { return c.dataset.text.indexOf(w) >= 0; });
      if (ok && !none && typeFilter && typeFilter.value) ok = c.dataset.type === typeFilter.value;
      if (ok && !none && c.dataset.scannable !== 'true' && !(showAll && showAll.checked)) ok = false;
      // the chosen card stays visible whatever the filters
      if (c.querySelector('input').checked) ok = true;
      c.hidden = !ok;
      if (ok && !none) shown++;
    });
    $('ftswEmpty').hidden = shown > 0 || !(words.length || (typeFilter && typeFilter.value));
  }
  if (search) search.addEventListener('input', filterCards);
  if (typeFilter) typeFilter.addEventListener('change', filterCards);
  if (showAll) showAll.addEventListener('change', filterCards);

  var label = $('ftsw-label'), id = $('ftsw-id'), platform = $('ftsw-platform');
  var fileCard = $('ftswFile'), olBox = $('ftswOl'), olInput = $('ftswOlInput'), olSummaryBox = $('ftswOlSummary'), olChips = $('ftswOlNamespaces'), ol = null;
  var namespaceField = $('ftsw-lineageNamespace'), namespaceTouched = namespaceField.value !== '';
  function fileChosen() { return !!fileCard && fileCard.checked; }
  // the platform a namespace stands for (SourceWizard.platformForNamespace, same table)
  function platformOfNamespace(ns) {
    var m = /^([a-z0-9+.\-]+):\/\//i.exec(ns || ''), scheme = m ? m[1].toLowerCase() : '';
    if (!scheme) return 'OTHER';
    if (scheme.indexOf('snowflake') === 0) return 'SNOWFLAKE';
    if (scheme.indexOf('databricks') === 0) return 'DATABRICKS';
    if (scheme.indexOf('bigquery') === 0) return 'BIGQUERY';
    if (scheme.indexOf('postgres') === 0) return 'POSTGRESQL';
    if (scheme.indexOf('oracle') === 0) return 'ORACLE';
    if (['sqlserver', 'mssql', 'azuresql'].indexOf(scheme) >= 0) return 'SQLSERVER';
    if (['mysql', 'mariadb'].indexOf(scheme) >= 0) return 'MYSQL';
    if (scheme === 'h2') return 'H2';
    if (scheme === 'kafka') return 'KAFKA';
    if (scheme === 'ebx') return 'EBX';
    if (['s3', 's3a', 'gs', 'abfss', 'wasbs', 'hdfs', 'file'].indexOf(scheme) >= 0) return 'FILES';
    return 'OTHER';
  }
  function useNamespace(ns, byUser) {
    namespaceField.value = ns;
    if (byUser) namespaceTouched = true;
    namespaceOk();
    var bare = ns.replace(/^[a-z0-9+.\-]+:\/\//i, '');
    if (!labelTouched) label.value = bare;
    if (!idTouched) { id.value = suggest(bare); idState(true); }
    if (!platformTouched) platform.value = platformOfNamespace(ns);
    scopeFamily();
    chips();
  }
  function chips() {
    olChips.textContent = '';
    olChips.hidden = !(fileChosen() && ol && ol.summary.namespaces.length);
    if (olChips.hidden) return;
    var lead = document.createElement('p');
    lead.className = 'ftpw-hint';
    lead.textContent = T['ol.namespacePick'];
    olChips.appendChild(lead);
    ol.summary.namespaces.forEach(function (ns) {
      if (!ns) return;
      var b = document.createElement('button');
      b.type = 'button';
      b.className = 'ftmk-chip' + (ns === namespaceField.value.trim() ? ' on' : '');
      b.textContent = fillText(T['ol.namespaceRow'], ns, ol.summary.byNs[ns]);
      b.addEventListener('click', function () { useNamespace(ns, true); });
      olChips.appendChild(b);
    });
    var others = ol.summary.namespaces.filter(function (ns) { return ns && ns !== namespaceField.value.trim(); }).length;
    if (others) {
      var note = document.createElement('p');
      note.className = 'ftpw-hint';
      note.textContent = fillText(T['ol.otherNamespaces'], others);
      olChips.appendChild(note);
    }
  }
  if (olInput) olInput.addEventListener('change', function () {
    ol = null;
    olSummaryBox.textContent = T['ol.reading'];
    olRead(olInput.files && olInput.files[0], T).then(function (read) {
      ol = read;
      olSummaryBox.textContent = '';
      mark('connector', '');
      if (!namespaceTouched && read.summary.namespaces[0]) useNamespace(read.summary.namespaces[0], false);
      olSummaryBox.appendChild(olSummaryNode(read, T, namespaceField.value.trim()));
      chips();
    }, function (e) { olSummaryBox.textContent = e.message; olSummaryBox.classList.add('ftsw-warn-text'); });
  });
  var labelTouched = label.value !== '', idTouched = id.value !== '', platformTouched = platform.value !== '';
  function suggest(text) {
    var s = String(text || '').normalize('NFD').replace(/[̀-ͯ]+/g, '').replace(/([a-z0-9])([A-Z])/g, '$1_$2').toUpperCase().replace(/[^A-Z0-9]+/g, '_').replace(/^_+|_+$/g, '');
    if (s && !/^[A-Z]/.test(s)) s = 'S_' + s;
    s = s.slice(0, 40).replace(/_+$/, '');
    if (!s || ids.indexOf(s) < 0) return s;
    for (var i = 2; i < 100; i++) {
      var suffix = '_' + i, candidate = s.slice(0, 40 - suffix.length) + suffix;
      if (ids.indexOf(candidate) < 0) return candidate;
    }
    return s;
  }
  function choose() {
    var card = chosenCard();
    cards.forEach(function (c) { c.classList.toggle('on', c === card); });
    $('ftswNoConnection').value = card && card.classList.contains('ftsw-none') ? '1' : '';
    $('ftswOlFile').value = fileChosen() ? '1' : '';
    if (olBox) olBox.hidden = !fileChosen();
    // back on the file after another card: the name, identifier and platform not typed by the user follow the file again
    if (fileChosen() && ol && namespaceField.value.trim()) useNamespace(namespaceField.value.trim(), false);
    // nothing is scanned from a file: the schemas to inventory do not apply
    $('ftswScope').hidden = fileChosen();
    chips();
    if (card) mark('connector', '');
    if (!card || card.classList.contains('ftsw-none')) { scopeFamily(); access(); return; }
    if (!labelTouched) label.value = card.dataset.label;
    if (!idTouched) { id.value = suggest(card.dataset.id); idState(true); }
    if (!platformTouched) platform.value = card.dataset.platform;
    scopeFamily();
    access();
  }
  cards.forEach(function (c) { c.querySelector('input').addEventListener('change', choose); });

  // a connection created in the Connectors module: the list is read again, what was typed is kept
  $('ftswReload').addEventListener('click', function () {
    var submit = $('ftswReloadSubmit');
    if (submit) submit.click();
  });

  // ---------------------------------------------------------------- 2. description
  function idState(quiet) {
    var v = id.value.trim(), box = root.querySelector('[data-field="id"]'), line = box.querySelector('.ftpw-msg');
    box.classList.remove('ftpw-good');
    if (!v) { mark('id', quiet ? '' : T.required); return false; }
    if (!/^[A-Z][A-Z0-9_]{0,39}$/.test(v)) { mark('id', T.idInvalid); return false; }
    if (ids.indexOf(v) >= 0) { mark('id', T.idTaken); return false; }
    mark('id', '');
    box.classList.add('ftpw-good');
    line.textContent = T.idFree;
    return true;
  }
  label.addEventListener('input', function () {
    labelTouched = label.value !== '';
    if (!idTouched && !chosenCard()) { id.value = suggest(label.value); idState(true); }
    if (label.value.trim()) mark('label', '');
  });
  id.addEventListener('input', function () {
    idTouched = id.value !== '';
    var at = id.selectionStart;
    id.value = id.value.toUpperCase().replace(/[^A-Z0-9_]/g, '_');
    try { id.setSelectionRange(at, at); } catch (e) { /* not focusable */ }
    idState(true);
  });
  platform.addEventListener('change', function () { platformTouched = platform.value !== ''; if (platform.value) mark('platform', ''); scopeFamily(); });

  // ---------------------------------------------------------------- 3. scope: the label follows the platform
  function scopeFamily() {
    var option = platform.value ? platform.options[platform.selectedIndex] : null, family = option ? option.getAttribute('data-family') : 'sql';
    all('#ftswScope [data-family]').forEach(function (el) { el.hidden = el.getAttribute('data-family') !== family; });
  }
  function access() {
    var card = chosenCard(), box = $('ftswAccess');
    if (!box) return;
    var possible = !!card && card.dataset.grant === 'true';
    // shown when the connection can run statements, or when something was already typed
    box.hidden = !possible && !value('ftsw-grantSql') && !value('ftsw-revokeSql');
  }
  function namespaceOk() {
    var v = value('ftsw-lineageNamespace');
    var ok = !v || v.indexOf('://') > 0;
    // a source filled from a file needs it: it is how the file's tables land on the source
    if (ok && !v && fileChosen()) { mark('lineageNamespace', T.required); return false; }
    mark('lineageNamespace', ok ? '' : T.namespace);
    return ok;
  }
  $('ftsw-lineageNamespace').addEventListener('input', function () { namespaceTouched = true; namespaceOk(); chips(); });
  function revokeOk(quiet) {
    var ok = !value('ftsw-grantSql') || !!value('ftsw-revokeSql');
    mark('revokeSql', ok || quiet ? '' : T.revokeMissing);
    return ok;
  }
  $('ftsw-revokeSql').addEventListener('input', function () { revokeOk(true); });

  // ---------------------------------------------------------------- checks per step
  function valid(n, quiet) {
    if (n === 1) {
      var ok = !!chosenCard();
      if (!quiet) mark('connector', ok ? '' : T.chooseConnection);
      if (ok && fileChosen() && !ol) { if (!quiet) mark('connector', T['ol.chooseFile']); return false; }
      return ok;
    }
    if (n === 2) {
      var good = true;
      if (!label.value.trim()) { good = false; if (!quiet) mark('label', T.required); }
      if (!idState(quiet)) good = false;
      if (!platform.value) { good = false; if (!quiet) mark('platform', T.required); }
      return good;
    }
    if (n === 3) return namespaceOk() & revokeOk(quiet) ? true : false;
    return true;
  }

  // ---------------------------------------------------------------- 4. review
  function review() {
    var card = chosenCard(), none = !card || card.classList.contains('ftsw-none');
    // without a connection the catalog creates no flow: the step's lead and the list's hint say what happens instead
    var lead = root.querySelector('.ftpw-panel[data-step="4"] .ftpw-lead'), hint = $('ftswFlowsHint');
    if (lead && lead.dataset.base === undefined) lead.dataset.base = lead.textContent;
    if (hint && hint.dataset.base === undefined) hint.dataset.base = hint.textContent;
    if (lead) lead.textContent = fileChosen() ? T['ol.reviewLead'] : none ? T.reviewLeadNone : lead.dataset.base;
    if (hint) { hint.textContent = fileChosen() ? T['ol.reviewHint'] : hint.dataset.base; hint.hidden = none && !fileChosen(); }
    var rows = {
      connector: none ? (fileChosen() ? T['ol.fileKind'] : T.noConnection) : card.dataset.label + ' (' + card.dataset.id + ')',
      olFile: fileChosen() && ol ? fillText(T['ol.fileRow'], ol.name, ol.summary.usable) : '',
      label: value('ftsw-label'), id: value('ftsw-id'), platform: optionText('ftsw-platform'),
      environment: (root.querySelector('input[name="ftswEnvironment"]:checked') || { nextSibling: { textContent: '' } }).nextSibling.textContent,
      owner: optionText('ftsw-owner'), description: value('ftsw-description'), schemaFilter: value('ftsw-schemaFilter'),
      lineageNamespace: value('ftsw-lineageNamespace'), grantSql: value('ftsw-grantSql')
    };
    Object.keys(rows).forEach(function (k) {
      var row = root.querySelector('#ftswSummary [data-row="' + k + '"]');
      if (!row) return;
      row.hidden = k === 'olFile' && !fileChosen();
      row.querySelector('dd').textContent = rows[k] || T.none;
      row.classList.toggle('ftsw-empty', !rows[k]);
    });
    var list = $('ftswFlows');
    list.textContent = '';
    var flows = none ? [] : (card.dataset.flows || '').split(',').filter(Boolean);
    if (!none && card.dataset.grant === 'true' && value('ftsw-grantSql')) flows = flows.concat(['grant', 'revoke']);
    if (fileChosen() && ol) {
      var fileLine = document.createElement('li');
      fileLine.className = 'ok';
      fileLine.textContent = fillText(T['ol.fileFlow'], ol.name, ol.summary.byNs[value('ftsw-lineageNamespace')] || 0);
      list.appendChild(fileLine);
      return;
    }
    if (!flows.length) {
      var li = document.createElement('li');
      li.className = 'todo';
      li.textContent = none ? T.flowsNone : T.flowsUnknown;
      list.appendChild(li);
      return;
    }
    flows.forEach(function (f) {
      var li = document.createElement('li');
      li.className = 'ok';
      li.textContent = T['flow.' + f] || f;
      list.appendChild(li);
    });
    if (!none && card.dataset.active === 'false') {
      var warn = document.createElement('li');
      warn.className = 'todo';
      warn.textContent = T.inactive;
      list.appendChild(warn);
    }
  }

  // ---------------------------------------------------------------- moving between the steps
  function go(n) {
    step = Math.max(1, Math.min(LAST, n));
    reached = Math.max(reached, step);
    all('.ftpw-panel').forEach(function (p) { p.hidden = parseInt(p.dataset.step, 10) !== step; });
    all('.ftpw-steps li').forEach(function (li) {
      var i = parseInt(li.dataset.step, 10);
      li.classList.toggle('current', i === step);
      li.classList.toggle('done', i < step && valid(i, true));
      li.querySelector('button').disabled = i > reached;
      if (i === step) li.setAttribute('aria-current', 'step'); else li.removeAttribute('aria-current');
    });
    $('ftswBack').hidden = step === 1;
    $('ftswNext').hidden = step === LAST;
    $('ftswCreate').hidden = step !== LAST;
    $('ftswProgress').textContent = fill(T.progress, step, LAST);
    if (step === 1) filterCards();
    if (step === LAST) review();
    if (step === 2 || step === 3) {
      var first = root.querySelector('.ftpw-panel[data-step="' + step + '"] input:not([type=hidden]),.ftpw-panel[data-step="' + step + '"] select');
      if (first) { try { first.focus({ preventScroll: true }); } catch (e) { /* hidden */ } }
    }
    if (displayed) root.scrollIntoView({ block: 'start' });
    displayed = true;
  }
  function dismiss() { var alert = root.querySelector('[role=alert]'); if (alert) alert.parentNode.removeChild(alert); }
  function forward() {
    if (!valid(step, false)) return false;
    dismiss();
    go(step + 1);
    return true;
  }
  $('ftswNext').addEventListener('click', forward);
  $('ftswBack').addEventListener('click', function () { go(step - 1); });
  all('.ftpw-steps li').forEach(function (li) {
    li.querySelector('button').addEventListener('click', function () {
      var n = parseInt(li.dataset.step, 10);
      for (var i = step; i < n; i++) { if (!valid(i, false)) { go(i); return; } }
      if (n > step) dismiss();
      go(n);
    });
  });
  // Enter in a one-line field moves on instead of posting the EBX form (in a radio or a select too)
  root.addEventListener('keydown', function (e) {
    if (e.key !== 'Enter' || !e.target || (e.target.tagName !== 'INPUT' && e.target.tagName !== 'SELECT')) return;
    e.preventDefault();
    if (step < LAST && e.target.type !== 'search') forward();
  });

  // ---------------------------------------------------------------- creating
  $('ftswCreate').addEventListener('click', function () {
    for (var i = 1; i < LAST; i++) { if (!valid(i, false)) { go(i); return; } }
    var submit = $('ftswSubmit');
    if (!submit) return;
    $('ftswCreate').disabled = true;
    if (!(fileChosen() && ol)) { submit.click(); return; }
    // the file waits in this browser for the page that follows, which imports it once the source exists
    olStore('put', root.dataset.user || '', { source: value('ftsw-id'), namespace: value('ftsw-lineageNamespace'), name: ol.name, size: ol.size, at: Date.now(), events: ol.events })
      .then(function () { submit.click(); }, function () { submit.click(); /* not kept: the page that follows asks for the file again */ });
  });

  // ---------------------------------------------------------------- leaving
  function leave() {
    if (origin) { window.top.location.href = origin; return; }
    var close = $('ftswClose');
    if (close) close.click();
  }
  $('ftswCancel').addEventListener('click', leave);
  var ebxClose = $('ftswClose');
  if (ebxClose && origin) ebxClose.addEventListener('click', function (e) { e.preventDefault(); e.stopImmediatePropagation(); leave(); }, true);
  $('ftswStandard').addEventListener('click', function () {
    if (origin) remember(root, root.dataset.origin, origin);
    window.top.location.href = scoped(root.dataset.standard);
  });

  // ---------------------------------------------------------------- first display (or back from a refusal, values kept)
  if (chosenCard()) cards.forEach(function (c) { c.classList.toggle('on', c === chosenCard()); });
  // back from a refusal with a file chosen: the file kept at "Create" is read again; a file kept too long is dropped
  olStore('get', root.dataset.user || '').then(function (pending) {
    if (!pending) return;
    if (Date.now() - (pending.at || 0) >= OL_KEEP_MS) { olStore('delete', root.dataset.user || ''); return; }
    if (!fileChosen() || ol || !pending.events) return;
    ol = { name: pending.name, size: pending.size, events: pending.events, summary: olSummary(pending.events) };
    olSummaryBox.textContent = '';
    olSummaryBox.appendChild(olSummaryNode(ol, T, namespaceField.value.trim()));
    chips();
  }, function () { /* no IndexedDB: nothing kept */ });
  scopeFamily();
  access();
  if (id.value) idState(true);
  reached = root.querySelector('[role=alert]') ? LAST : step;
  go(step);
})();
