/*
 * The data product wizard (ProductWizardPage): five steps shown one at a time, checks as the user types, the
 * posted fields kept up to date, and the way out to EBX's standard form. Nothing here is trusted by the server:
 * ProductWizard.problems replays every rule when the form is posted.
 */
(function () {
  'use strict';

  // ---------------------------------------------------------------- where the wizard was opened from
  // the origin belongs to the EBX user (data-user, written by the server): ftdcStore keys it by the user, and deletes the other users' keys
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
  function remember(root, id, url) {
    storeOf(root).set('session', root.dataset.originKey, '', { id: id, url: url });
  }
  /** The same address inside the perspective the page runs in, when there is one. */
  function scoped(href) {
    var m = /\/ui\/custom\/([^\/]+)\//.exec(window.top.location.pathname);
    return m ? href.split('/ui/advanced/data/').join('/ui/custom/' + m[1] + '/data/') : href;
  }

  // ---------------------------------------------------------------- the page shown once the product exists
  var done = document.getElementById('ftpwDone');
  if (done) {
    var back = originOf(done) || done.dataset.explorer;
    var open = document.getElementById('ftpwOpen'), toExplorer = document.getElementById('ftpwToExplorer'), again = document.getElementById('ftpwAgain');
    if (back && toExplorer) toExplorer.setAttribute('href', back);
    // the record's Close comes back to the explorer, like a card's Open does
    if (open) open.addEventListener('click', function () { if (back) remember(done, done.dataset.recordOrigin, back); });
    if (again) again.addEventListener('click', function () { if (back) remember(done, done.dataset.origin, back); });
    hideBar();
    if (done.dataset.openNow === 'true' && open) { if (back) remember(done, done.dataset.recordOrigin, back); window.top.location.href = scoped(open.getAttribute('href')); }
    return;
  }

  var root = document.getElementById('ftpw');
  if (!root) return;
  var T = {};
  try { T = JSON.parse(root.dataset.messages || '{}'); } catch (e) { T = {}; }
  var LAST = 5, step = parseInt(root.dataset.step, 10) || 1, reached = step, displayed = false;
  var codes = (root.dataset.codes || '').split(',').filter(Boolean);
  var origin = originOf(root) || root.dataset.explorer;

  function $(id) { return document.getElementById(id); }
  function all(selector, scope) { return Array.prototype.slice.call((scope || root).querySelectorAll(selector)); }
  function value(id) { var el = $(id); return el ? el.value.trim() : ''; }
  function fill(text) { var args = arguments; return String(text || '').replace(/\{(\d+)\}/g, function (_, i) { return args[parseInt(i, 10) + 1]; }); }
  function optionText(id) { var el = $(id); return el && el.value ? el.options[el.selectedIndex].text : ''; }
  function hideBar() { ['ftpwSubmit'].forEach(function (id) { var b = $(id); if (b) b.style.display = 'none'; }); }
  hideBar();

  // ---------------------------------------------------------------- field messages
  function mark(field, message) {
    var box = root.querySelector('[data-field="' + field + '"]');
    if (!box) return;
    box.classList.toggle('ftpw-bad', !!message);
    var line = box.querySelector('.ftpw-msg');
    if (line) line.textContent = message || '';
  }

  // ---------------------------------------------------------------- 1. identity: the code follows the name until it is edited
  var nameInput = $('ftpw-name'), codeInput = $('ftpw-code'), codeTouched = codeInput.value !== '';
  function suggest(name) {
    var code = name.normalize('NFD').replace(/[\u0300-\u036f]+/g, '').toUpperCase().replace(/[^A-Z0-9]+/g, '_').replace(/^_+|_+$/g, '');
    if (code && !/^[A-Z]/.test(code)) code = 'P_' + code;
    return code.slice(0, 60).replace(/_+$/, '');
  }
  function codeState(quiet) {
    var code = codeInput.value.trim(), box = root.querySelector('[data-field="code"]'), line = box.querySelector('.ftpw-msg');
    box.classList.remove('ftpw-good');
    if (!code) { mark('code', quiet ? '' : T.required); return false; }
    if (!/^[A-Z][A-Z0-9_]{1,59}$/.test(code)) { mark('code', T.codeInvalid); return false; }
    if (codes.indexOf(code) >= 0) { mark('code', T.codeTaken); return false; }
    mark('code', '');
    box.classList.add('ftpw-good');
    line.textContent = T.codeFree;
    return true;
  }
  nameInput.addEventListener('input', function () {
    if (!codeTouched) { codeInput.value = suggest(nameInput.value); codeState(true); }
    if (nameInput.value.trim()) mark('name', '');
  });
  codeInput.addEventListener('input', function () {
    codeTouched = codeInput.value !== '';
    var at = codeInput.selectionStart;
    codeInput.value = codeInput.value.toUpperCase().replace(/[^A-Z0-9_]/g, '_');
    try { codeInput.setSelectionRange(at, at); } catch (e) { /* not focusable */ }
    codeState(true);
  });
  var description = $('ftpw-description'), counter = $('ftpwDescriptionCount');
  function count() { counter.textContent = description.value.length + ' / 4000'; }
  description.addEventListener('input', count);
  count();
  // the owner of the domain is proposed as the product's data owner, as long as none was chosen by hand
  var domain = $('ftpw-domain'), owner = $('ftpw-owner'), ownerTouched = owner.value !== '';
  owner.addEventListener('change', function () { ownerTouched = owner.value !== ''; });
  domain.addEventListener('change', function () {
    var proposed = domain.value ? domain.options[domain.selectedIndex].getAttribute('data-owner') : '';
    if (!ownerTouched && proposed) owner.value = proposed;
    filterAssets();
  });

  // ---------------------------------------------------------------- 2. member assets
  var rows = all('.ftpw-asset'), search = $('ftpwAssetSearch'), sourceFilter = $('ftpwAssetSource'), domainOnly = $('ftpwAssetDomain'), chosenOnly = $('ftpwAssetChosen');
  function chosen() { return rows.filter(function (r) { return r.querySelector('input').checked; }); }
  function filterAssets() {
    var words = search.value.toLowerCase().split(/\s+/).filter(Boolean), shown = 0;
    rows.forEach(function (r) {
      var ok = words.every(function (w) { return r.dataset.text.indexOf(w) >= 0; });
      if (ok && sourceFilter.value) ok = r.dataset.source === sourceFilter.value;
      if (ok && domainOnly.checked && domain.value) ok = r.dataset.domain === domain.value;
      if (ok && chosenOnly.checked) ok = r.querySelector('input').checked;
      r.hidden = !ok;
      if (ok) shown++;
    });
    $('ftpwAssetEmpty').style.display = shown ? 'none' : 'block';
  }
  function basket() {
    var picked = chosen(), total = 0;
    picked.forEach(function (r) { total += parseInt(r.dataset.trust, 10) || 0; r.classList.add('on'); });
    rows.forEach(function (r) { if (!r.querySelector('input').checked) r.classList.remove('on'); });
    // asset keys (source:qualifiedName) can hold commas: each one is encoded, ProductWizard.keyList decodes them
    $('ftpwAssets').value = picked.map(function (r) { return encodeURIComponent(r.dataset.id); }).join(',');
    $('ftpwBasket').textContent = picked.length ? fill(T.selected, picked.length) + ' \u00b7 ' + fill(T.avgTrust, Math.round(total / picked.length)) : T.noneSelected;
    native();
  }
  [search, sourceFilter, domainOnly, chosenOnly].forEach(function (el) { el.addEventListener(el.type === 'search' ? 'input' : 'change', filterAssets); });
  rows.forEach(function (r) { r.querySelector('input').addEventListener('change', function () { basket(); if (chosenOnly.checked) filterAssets(); }); });

  // ---------------------------------------------------------------- 3. tags
  var tagButtons = all('.ftpw-tag');
  function tags() { $('ftpwTags').value = tagButtons.filter(function (b) { return b.classList.contains('on'); }).map(function (b) { return b.dataset.tag; }).join(','); }
  tagButtons.forEach(function (b) {
    b.addEventListener('click', function () { b.classList.toggle('on'); b.setAttribute('aria-pressed', b.classList.contains('on') ? 'true' : 'false'); tags(); });
  });

  // ---------------------------------------------------------------- 4. channels
  var port = $('ftpwPort'), portFields = $('ftpwPortFields');
  function native() {
    var text = $('ftpwNativeText');
    if (!text) return;
    var inEbx = chosen().some(function (r) { return r.dataset.platform === 'EBX'; });
    text.textContent = inEbx ? T.nativeYes : T.nativeNo;
    $('ftpwNative').classList.toggle('on', inEbx);
  }
  function portState() { if (portFields) portFields.hidden = !port.checked; }
  if (port) port.addEventListener('change', portState);

  // ---------------------------------------------------------------- what each step requires before moving on
  function valid(n, quiet) {
    var ok = true;
    if (n === 1) {
      if (!nameInput.value.trim()) { if (!quiet) mark('name', T.required); ok = false; } else mark('name', '');
      if (!codeState(quiet)) ok = false;
      var url = value('ftpw-url');
      if (url && !/^https?:\/\/\S+$/i.test(url)) { if (!quiet) mark('url', T.url); ok = false; } else mark('url', '');
    }
    if (n === 4 && port && port.checked) {
      if (!value('ftpw-portSource')) { if (!quiet) mark('portSource', T.portMissing); ok = false; } else mark('portSource', '');
      var lag = value('ftpw-portLag');
      if (lag && !/^[1-9]\d*$/.test(lag)) { if (!quiet) mark('portLag', T.lag); ok = false; } else mark('portLag', '');
    }
    return ok;
  }
  function publishable() { return !!description.value.trim() && !!owner.value && chosen().length > 0; }

  // ---------------------------------------------------------------- 5. review
  function review() {
    var picked = chosen(), total = 0;
    picked.forEach(function (r) { total += parseInt(r.dataset.trust, 10) || 0; });
    var trust = picked.length ? Math.round(total / picked.length) : 0;
    var channels = [];
    if (picked.some(function (r) { return r.dataset.platform === 'EBX'; })) channels.push('EBX');
    if (port && port.checked && value('ftpw-portSource')) channels.push(fill(T.portTo, optionText('ftpw-portSource')));
    var refresh = root.querySelector('input[name="ftpwRefresh"]:checked');
    var summary = {
      name: nameInput.value.trim(), code: codeInput.value.trim(), domain: optionText('ftpw-domain'), description: description.value.trim(),
      assets: picked.length ? fill(T.selected, picked.length) + ' \u2014 ' + picked.slice(0, 6).map(function (r) { return r.querySelector('b').textContent; }).join(', ') + (picked.length > 6 ? '\u2026' : '') : '',
      owner: optionText('ftpw-owner'), technicalExpert: optionText('ftpw-technicalExpert'), refreshFrequency: refresh ? refresh.parentNode.textContent.trim() : '',
      sla: value('ftpw-sla'), tags: tagButtons.filter(function (b) { return b.classList.contains('on'); }).map(function (b) { return b.textContent; }).join(', '), channels: channels.join(', ')
    };
    Object.keys(summary).forEach(function (k) {
      var dd = root.querySelector('#ftpwSummary [data-row="' + k + '"] dd');
      if (!dd) return;
      dd.textContent = summary[k] || T.none;
      dd.classList.toggle('ftpw-none', !summary[k]);
    });
    var checks = [
      ['check.description', !!summary.description, 1], ['check.owner', !!summary.owner, 3], ['check.assets', picked.length > 0, 2], ['check.domain', !!summary.domain, 1],
      ['check.trust', picked.length > 0 && trust >= 50, 2], ['check.channel', channels.length > 0, 4], ['check.sla', !!summary.sla || (refresh && refresh.value !== 'UNKNOWN'), 3]
    ];
    var list = $('ftpwChecks');
    list.textContent = '';
    checks.forEach(function (c) {
      var li = document.createElement('li'), link = document.createElement('button');
      li.className = c[1] ? 'ok' : 'todo';
      link.type = 'button';
      link.textContent = T[c[0]];
      link.addEventListener('click', function () { go(c[2]); });
      li.appendChild(link);
      list.appendChild(li);
    });
    var published = root.querySelector('input[name="ftpwStatus"][value="PUBLISHED"]'), draft = root.querySelector('input[name="ftpwStatus"][value="DRAFT"]');
    published.disabled = !publishable();
    if (published.disabled && published.checked) draft.checked = true;
    mark('status', published.disabled ? T.publishBlocked : '');
    root.querySelector('[data-field="status"]').classList.remove('ftpw-bad');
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
    $('ftpwBack').hidden = step === 1;
    $('ftpwNext').hidden = step === LAST;
    $('ftpwCreate').hidden = step !== LAST;
    $('ftpwProgress').textContent = fill(T.progress, step, LAST);
    if (step === 2) filterAssets();
    if (step === LAST) review();
    var first = root.querySelector('.ftpw-panel[data-step="' + step + '"] input:not([type=hidden]),.ftpw-panel[data-step="' + step + '"] select,.ftpw-panel[data-step="' + step + '"] textarea');
    if (first && step !== 2) { try { first.focus({ preventScroll: true }); } catch (e) { /* hidden */ } }
    if (displayed) root.scrollIntoView({ block: 'start' });
    displayed = true;
  }
  // what the server refused stays on screen until the user moves on from the step it reopened
  function dismiss() { var alert = root.querySelector('[role=alert]'); if (alert) alert.parentNode.removeChild(alert); }
  function forward() {
    if (!valid(step, false)) return false;
    dismiss();
    go(step + 1);
    return true;
  }
  $('ftpwNext').addEventListener('click', forward);
  $('ftpwBack').addEventListener('click', function () { go(step - 1); });
  all('.ftpw-steps li').forEach(function (li) {
    li.querySelector('button').addEventListener('click', function () {
      var n = parseInt(li.dataset.step, 10);
      // going back is free; going forward passes the checks of every step in between
      for (var i = step; i < n; i++) { if (!valid(i, false)) { go(i); return; } }
      if (n > step) dismiss();
      go(n);
    });
  });
  // Enter in a one-line field moves on instead of posting the EBX form
  root.addEventListener('keydown', function (e) {
    if (e.key !== 'Enter' || !e.target || e.target.tagName !== 'INPUT') return;
    e.preventDefault();
    if (step < LAST && e.target.type !== 'search') forward();
  });

  // ---------------------------------------------------------------- creating
  function post(after) {
    for (var i = 1; i < LAST; i++) { if (!valid(i, false)) { go(i); return; } }
    $('ftpwAfter').value = after;
    basket();
    tags();
    var submit = $('ftpwSubmit');
    if (!submit) return;
    ['ftpwCreate', 'ftpwSwitchKeep'].forEach(function (id) { $(id).disabled = true; });
    submit.click();
  }
  $('ftpwCreate').addEventListener('click', function () { post('open'); });

  // ---------------------------------------------------------------- leaving: back to where the wizard was opened from
  function leave() {
    if (origin) { window.top.location.href = origin; return; }
    var close = $('ftpwClose');
    if (close) close.click();
  }
  $('ftpwCancel').addEventListener('click', leave);
  var ebxClose = $('ftpwClose');
  if (ebxClose && origin) ebxClose.addEventListener('click', function (e) { e.preventDefault(); e.stopImmediatePropagation(); leave(); }, true);

  // ---------------------------------------------------------------- the standard form, at any time
  function typed() { return !!(nameInput.value.trim() || description.value.trim() || chosen().length); }
  function standard() {
    // same origin id as the explorer's own "New": the standard form's Close and Save and close come back to it
    if (origin) remember(root, root.dataset.origin, origin);
    window.top.location.href = scoped(root.dataset.standard);
  }
  var modal = $('ftpwSwitch');
  $('ftpwStandard').addEventListener('click', function () {
    if (!typed()) { standard(); return; }
    var ready = valid(1, true);
    $('ftpwSwitchKeep').disabled = !ready;
    $('ftpwSwitchMissing').hidden = ready;
    modal.hidden = false;
    $('ftpwSwitchStay').focus();
  });
  $('ftpwSwitchStay').addEventListener('click', function () { modal.hidden = true; });
  $('ftpwSwitchEmpty').addEventListener('click', standard);
  $('ftpwSwitchKeep').addEventListener('click', function () { modal.hidden = true; post('standard'); });
  modal.addEventListener('click', function (e) { if (e.target === modal) modal.hidden = true; });
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && !modal.hidden) modal.hidden = true; });

  // ---------------------------------------------------------------- first display (or back from a refusal, values kept)
  basket();
  tags();
  portState();
  if (codeInput.value) codeState(true);
  // back from a refusal, every step was already visited
  reached = root.querySelector('[role=alert]') ? LAST : step;
  go(step);
})();
