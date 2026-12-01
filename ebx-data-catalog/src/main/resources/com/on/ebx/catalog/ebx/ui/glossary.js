(function () {
 'use strict';

 /* ── DOM refs ──────────────────────────────────────────────────────────── */
 const root    = document.querySelector('.ft-glossary'); if (!root) return;
 let L={};try{L=JSON.parse(root.dataset.messages||'{}');}catch(e){}
 function tr(k){const s=L[k],a=arguments;if(s==null)return k;if(!/\{\d+\}/.test(s))return s;return s.replace(/''/g,"'").replace(/\{(\d+)\}/g,(m,i)=>a[+i+1]===undefined?m:String(a[+i+1]));}
 const search  = document.getElementById('ftg-search');
 const status  = document.getElementById('ftg-status');
 const index   = document.getElementById('ftg-index');
 const list    = document.getElementById('ftg-terms');
 const tblBody = document.getElementById('ftg-tbl-body');
 const more    = document.getElementById('ftg-more');
 const message = document.getElementById('ftg-message');
 const cardView  = document.getElementById('ftg-card-view');
 const tableView = document.getElementById('ftg-table-view');
 const btnCard   = document.getElementById('ftg-view-card');
 const btnTable  = document.getElementById('ftg-view-table');

 /* ── State ─────────────────────────────────────────────────────────────── */
 // the page's state belongs to the EBX user (data-user, written by the server), never to the browser tab: ftdcStore keys it by the user
 const store = ftdcStore(root.dataset.user || ''), stateExtra = window.top.location.pathname;
 let letter = '', cursor = '', busy = false, done = false, generation = 0, count = 0;
 let restore = null, timer;
 let viewMode = 'card'; // 'card' | 'table'

 restore = store.get('session', 'ftg', stateExtra);
 if (restore) {
  if (search) search.value  = restore.q      || '';
  if (status) status.value  = restore.status || '';
  letter        = restore.letter || '';
  viewMode      = restore.view   || 'card';
 }

 /* ── View toggle ────────────────────────────────────────────────────────── */
 function applyView() {
  const isTable = viewMode === 'table';
  if (cardView)  cardView.hidden  = isTable;
  if (tableView) tableView.hidden = !isTable;
  // One shared paging button remains available in both layouts.
  if (more && more.style) more.style.display = '';
  if (btnCard)  btnCard.classList.toggle('is-active',  !isTable);
  if (btnTable) btnTable.classList.toggle('is-active',  isTable);
 }

 if (btnCard) {
  btnCard.addEventListener('click', function () {
   if (viewMode === 'card') return;
   viewMode = 'card';
   applyView();
   save('');
  });
 }

 if (btnTable) {
  btnTable.addEventListener('click', function () {
   if (viewMode === 'table') return;
   viewMode = 'table';
   applyView();
   // If no terms loaded yet, trigger first load
   if (count === 0) { reset(); } else { syncTableRows(); }
   save('');
  });
 }

 applyView();

 /* ── Alphabetical index ─────────────────────────────────────────────────── */
 function el(tag, text, css) {
  const n = document.createElement(tag);
  if (text) n.textContent = text;
  if (css)  n.className   = css;
  return n;
 }

 if (index) {
  ['', ...'ABCDEFGHIJKLMNOPQRSTUVWXYZ', '#'].forEach(function (l) {
   const button = el('button', l || tr('all'));
   button.type = 'button';
   button.dataset.letter = l;
   button.onclick = function () { letter = button.dataset.letter; restore = null; reset(); };
   index.appendChild(button);
  });
 }

 /* ── Session restore helpers ────────────────────────────────────────────── */
 function save(key) {
  store.set('session', 'ftg', stateExtra, {
    q: search ? search.value : '', status: status ? status.value : '', letter: letter, count: count, key: key, view: viewMode
   });
 }

 /* ── Card renderer ──────────────────────────────────────────────────────── */
 function renderCard(t) {
  if (!list) return;
  const article = el('article', null, 'ftg-term');
  article.dataset.key = t.key;
  const heading = el('h2');
  const link = el('a', t.label);
  const url = new URL(root.dataset.table, window.top.location.href);
  url.searchParams.set('workspaceDisplay', 'record:' + t.predicate);
  link.href = url.href; link.target = '_top';
  const openRecord = function () { leaveFor(t.key); };
  link.onclick = openRecord;
  heading.appendChild(link); article.appendChild(heading);
  article.appendChild(el('p', t.definition || tr('noDefinition'), 'ftg-definition'));
  const synonyms = Array.isArray(t.synonyms) ? t.synonyms.join(', ') : (t.synonyms || '');
  if (synonyms) article.appendChild(el('p', tr('alsoKnownAs', synonyms), 'ftg-synonyms'));
  const footer = el('div', null, 'ftg-term-footer');
  const badges = el('div', null, 'ftg-badges');
  if (t.status)  badges.appendChild(el('span', tr('lifecycle', L['status.' + t.status] || String(t.status).toLowerCase()), 'ftg-badge ' + cssToken(t.status)));
  if (t.domain)  badges.appendChild(el('span', t.domain, 'ftg-badge'));
  if (t.owner)   badges.appendChild(el('span', t.owner,  'ftg-badge'));
  footer.appendChild(badges);
  const edit = el('a', t.editMode === 'DIRECT' ? tr('edit') : tr('requestEdit'), 'ftg-edit');
  edit.href = editHref(t, url);
  edit.target = '_top';
  edit.title = t.editMode === 'DIRECT' ? tr('editTitle') : tr('requestTitle');
  edit.setAttribute('aria-label', edit.title); edit.onclick = openRecord;
  footer.appendChild(edit);
  article.appendChild(footer); list.appendChild(article);
 }

 /* ── Leaving the page for a record ──────────────────────────────────────── */
 // where the reader was (filters, view, how far the list was loaded, the term) and the page to come back to
 function leaveFor(key) {
  save(key);
  store.set('session', 'ftdcOrigin', '', { id: '/root/GlossaryTerm|' + key, url: window.top.location.href });
 }

 // the edit entry of a term: its record form when the reader may edit it, else the request of an edit
 function editHref(t, recordUrl) {
  if (t.editMode === 'DIRECT') return recordUrl.href;
  const requestUrl = new URL(root.dataset.table, window.top.location.href);
  requestUrl.searchParams.set('predicate', t.predicate);
  requestUrl.searchParams.set('service', 'GlossaryEdit');
  requestUrl.searchParams.set('serviceMode', 'RECORD');
  return requestUrl.href;
 }

 /* ── Table renderer ─────────────────────────────────────────────────────── */
 const allTerms = [];

 // a stored code as a CSS class name: letters, digits, hyphen and underscore only (a status is written into markup)
 function cssToken(s) {
  return String(s == null ? '' : s).toLowerCase().replace(/[^a-z0-9_-]/g, '');
 }

 function statusClass(s) {
  if (!s) return '';
  return 'ftg-status ftg-status-' + cssToken(s);
 }

 function renderTableRow(t) {
  if (!tblBody) return;
  const url = new URL(root.dataset.table, window.top.location.href);
  url.searchParams.set('workspaceDisplay', 'record:' + t.predicate);

  const initials = t.owner ? String(t.owner).split(' ').map(function (w) { return w[0] || ''; }).join('').substring(0, 2).toUpperCase() : '';
  const direct = t.editMode === 'DIRECT';

  const row = document.createElement('tr');
  row.dataset.key = t.key;
  // every value is escaped; the links carry the term's key so that a click keeps the page's state (see the listener below)
  row.innerHTML =
   '<td class="col-name"><a href="' + esc(url.href) + '" target="_top" data-ftg-key="' + esc(t.key) + '">' + esc(t.label) + '</a></td>' +
   '<td class="col-definition"><span class="ftg-def-cell">' + esc(t.definition || '') + '</span></td>' +
   '<td class="col-owner">' + (t.owner
    ? '<span class="ftg-owner-cell"><span class="ftg-owner-avatar">' + esc(initials) + '</span>' + esc(t.owner) + '</span>'
    : '<span style="color:#9ba3b8">—</span>') + '</td>' +
   '<td class="col-status">' + (t.status
    ? '<span class="' + esc(statusClass(t.status)) + '">' + esc(L['status.' + t.status] || t.status) + '</span>'
    : '') + '</td>' +
   '<td class="col-domain">' + esc(t.domain || '') + '</td>' +
   '<td class="col-synonyms">' + esc(Array.isArray(t.synonyms) ? t.synonyms.join(', ') : (t.synonyms || '')) + '</td>' +
   '<td class="col-actions"><a class="ftg-tbl-edit" href="' + esc(editHref(t, url)) + '" target="_top" data-ftg-key="' + esc(t.key) + '" title="' +
    esc(direct ? tr('editTitle') : tr('requestTitle')) + '">' + esc(direct ? tr('edit') : tr('requestEdit')) + '</a></td>';

  tblBody.appendChild(row);
 }

 // a link of the table: the same state and return origin as a card's link
 if (tblBody) {
  tblBody.addEventListener('click', function (ev) {
   const target = ev && ev.target && ev.target.closest ? ev.target.closest('a[data-ftg-key]') : null;
   if (target) leaveFor(target.getAttribute('data-ftg-key'));
  });
 }

 function syncTableRows() {
  if (!tblBody) return;
  const existing = new Set(Array.from(tblBody.querySelectorAll('tr[data-key]')).map(function (r) { return r.dataset.key; }));
  allTerms.forEach(function (t) { if (!existing.has(t.key)) renderTableRow(t); });
 }

 /* ── Data loading ─────────────────────────────────────────────────────── */
 async function load() {
  if (busy || done) return;
  busy = true;
  if (more) more.disabled = true;
  if (message) message.textContent = tr('loading');
  const token = generation;
  try {
   const endpointEl = document.getElementById('ftg-endpoint');
   if (!endpointEl || !endpointEl.dataset.url) throw new Error(tr('failed'));
   const params = new URLSearchParams({
    q: search ? search.value.trim() : '',
    letter: letter,
    status: status ? status.value : '',
    after: cursor
   });
   const endpoint = new URL(endpointEl.dataset.url, window.top.location.href);
   params.forEach(function (value, key) { endpoint.searchParams.set(key, value); });
   const data = await new Promise(function (resolve, reject) {
    const handler = new EBX_AJAXResponseHandler();
    handler.handleAjaxResponseSuccess = function (text) {
     try { resolve(JSON.parse(text)); } catch (e) { reject(new Error(tr('invalid'))); }
    };
    handler.handleAjaxResponseFailed = function () { reject(new Error(tr('failed'))); };
    handler.sendRequest(endpoint.href);
   });
   if (token !== generation) return;
   if (data.error) throw new Error(data.error);

   data.terms.forEach(function (t) {
    allTerms.push(t);
    renderCard(t);
    if (viewMode === 'table' && tblBody) renderTableRow(t);
   });

   count += data.terms.length;
   cursor = data.next || '';
   done = !cursor;
   if (message) {
    message.textContent = count
     ? tr(done ? 'loadedEnd' : 'loadedMore', count)
     : tr('none');
   }
   if (more) {
    more.hidden = done;
    more.textContent = tr('more');
   }

   if (restore) {
    const shown = viewMode === 'table' && tblBody ? tblBody : list;
    if (shown) {
     const target = restore.key ? Array.from(shown.children).find(function (n) { return n.dataset.key === restore.key; }) : null;
     if (target) { target.scrollIntoView({ block: 'center' }); restore = null; }
     else if (done || count >= restore.count) restore = null;
    } else { restore = null; }
   }
  } catch (e) {
   if (token === generation) {
    restore = null;
    if (message) message.textContent = e.message;
    if (more) {
     more.hidden = false;
     more.textContent = tr('retry');
    }
   }
  } finally {
   if (token === generation) {
    busy = false;
    if (more) more.disabled = false;
    if (restore && !done) load();
   }
  }
 }

 function reset() {
  generation++; busy = false; done = false; cursor = ''; count = 0;
  allTerms.length = 0;
  if (list) list.replaceChildren();
  if (tblBody) tblBody.replaceChildren();
  if (more) more.hidden = false;
  if (index) {
   index.querySelectorAll('button').forEach(function (b) {
    b.setAttribute('aria-pressed', String(b.dataset.letter === letter));
   });
  }
  load();
 }

 function esc(s) {
  return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;');
 }

 /* ── Event wiring ─────────────────────────────────────────────────────── */
 if (search) search.oninput  = function () { clearTimeout(timer); restore = null; timer = setTimeout(reset, 250); };
 if (status) status.onchange = function () { restore = null; reset(); };
 if (more) more.onclick = load;
 const sentinel = document.getElementById('ftg-sentinel');
 if (sentinel && window.IntersectionObserver) {
  new IntersectionObserver(
   function (entries) { if (entries.some(function (e) { return e.isIntersecting; })) load(); },
   { rootMargin: '160px' }
  ).observe(sentinel);
 }

 reset();
})();
