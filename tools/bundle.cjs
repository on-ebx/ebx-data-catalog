/*
 * Audit D-23: the module's scripts show texts of the message bundle, handed to them by the page. The offline tests read
 * the same bundle: dictionary('en', 'journey.js.') is what Messages.dictionary(..., Locale.ENGLISH, "journey.js.")
 * puts in the page (keys without the prefix, raw patterns).
 */
const fs = require('fs');
const path = require('path');

const DIR = path.join(__dirname, '..', 'ebx-data-catalog', 'src', 'main', 'resources', 'com', 'on', 'ebx', 'catalog', 'ebx', 'ui');

/** The entries of a .properties file (ISO-8859-1, \uXXXX escapes, continuation lines). */
function load(lang) {
  const text = fs.readFileSync(path.join(DIR, 'Messages_' + lang + '.properties'), 'latin1');
  const out = {};
  const lines = text.split(/\r?\n/);
  for (let i = 0; i < lines.length; i++) {
    let line = lines[i].replace(/^\s+/, '');
    if (!line || line[0] === '#' || line[0] === '!') continue;
    while (/(^|[^\\])(\\\\)*\\$/.test(line) && i + 1 < lines.length) line = line.slice(0, -1) + lines[++i].replace(/^\s+/, '');
    const m = /^((?:\\.|[^=:\s\\])+)\s*[=:\s]\s*([\s\S]*)$/.exec(line);
    if (!m) { out[unescape(line)] = ''; continue; }
    out[unescape(m[1])] = unescape(m[2]);
  }
  return out;
}

function unescape(s) {
  return s.replace(/\\(u[0-9a-fA-F]{4}|.)/g, (all, c) => c[0] === 'u' && c.length === 5 ? String.fromCharCode(parseInt(c.slice(1), 16))
    : c === 'n' ? '\n' : c === 't' ? '\t' : c === 'r' ? '\r' : c === 'f' ? '\f' : c);
}

function dictionary(lang, prefix) {
  const all = load(lang);
  const out = {};
  Object.keys(all).forEach(k => { if (k.startsWith(prefix)) out[k.slice(prefix.length)] = all[k]; });
  return out;
}

module.exports = { load, dictionary };
