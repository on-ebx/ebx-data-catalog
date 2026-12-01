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
  function hideBar() { ['ftswSubmit', 'ftswReloadSubmit'].forEach(function (id) { var b = document.getElementById(id); if (b) b.style.display = 'none'; }); }

  // ---------------------------------------------------------------- the page shown once the source exists
  var done = document.getElementById('ftswDone');
  if (done) {
    var back = originOf(done) || done.dataset.explorer;
    var open = document.getElementById('ftswOpen'), toExplorer = document.getElementById('ftswToExplorer'), again = document.getElementById('ftswAgain');
    if (back && toExplorer) toExplorer.setAttribute('href', back);
    if (open) open.addEventListener('click', function () { if (back) remember(done, done.dataset.recordOrigin, back); });
    if (again) again.addEventListener('click', function () { if (back) remember(done, done.dataset.origin, back); });
    hideBar();
    return;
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
    if (card) mark('connector', '');
    if (!card || card.classList.contains('ftsw-none')) { scopeFamily(); return; }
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
    mark('lineageNamespace', ok ? '' : T.namespace);
    return ok;
  }
  $('ftsw-lineageNamespace').addEventListener('input', namespaceOk);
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
    var rows = {
      connector: none ? T.noConnection : card.dataset.label + ' (' + card.dataset.id + ')',
      label: value('ftsw-label'), id: value('ftsw-id'), platform: optionText('ftsw-platform'),
      environment: (root.querySelector('input[name="ftswEnvironment"]:checked') || { nextSibling: { textContent: '' } }).nextSibling.textContent,
      owner: optionText('ftsw-owner'), description: value('ftsw-description'), schemaFilter: value('ftsw-schemaFilter'),
      lineageNamespace: value('ftsw-lineageNamespace'), grantSql: value('ftsw-grantSql')
    };
    Object.keys(rows).forEach(function (k) {
      var row = root.querySelector('#ftswSummary [data-row="' + k + '"]');
      if (!row) return;
      row.querySelector('dd').textContent = rows[k] || T.none;
      row.classList.toggle('ftsw-empty', !rows[k]);
    });
    var list = $('ftswFlows');
    list.textContent = '';
    var flows = none ? [] : (card.dataset.flows || '').split(',').filter(Boolean);
    if (!none && card.dataset.grant === 'true' && value('ftsw-grantSql')) flows = flows.concat(['grant', 'revoke']);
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
    submit.click();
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
  scopeFamily();
  access();
  if (id.value) idState(true);
  reached = root.querySelector('[role=alert]') ? LAST : step;
  go(step);
})();
