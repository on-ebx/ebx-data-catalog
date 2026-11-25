// Runs a node-style test script (CommonJS, fs/path/vm/assert/process.argv) with macOS's JavaScriptCore, for a machine without `node`.
// Audit D3-04: the offline checks of tools/test_*.cjs could not run on the workstation that builds the packages.
//   osascript -l JavaScript tools/js_shim.js <script.cjs> [args...]       (tools/run_js.sh picks this or node)
// It is NOT a node: it provides only what the checks use (require of fs, path, vm, assert and relative files; process.argv/exitCode/exit;
// console; timers; URL and URLSearchParams; a vm whose "context" is the object handed in). A check that needs more fails with a
// ReferenceError or a message, never with a silent pass. The exit status is the check's: 0 when it passes, 1 when it throws or sets
// process.exitCode, process.exit(n) as written.
ObjC.import('Foundation');
ObjC.import('stdlib');

var G = (function () { return this; })() || globalThis;

function writeTo(handle, text) {
	handle.writeData($(String(text)).dataUsingEncoding($.NSUTF8StringEncoding));
}
function out(text) { writeTo($.NSFileHandle.fileHandleWithStandardOutput, text); }
function err(text) { writeTo($.NSFileHandle.fileHandleWithStandardError, text); }

// ---- console ---------------------------------------------------------------------------------------------------------------
function show(value) {
	if (typeof value === 'string') return value;
	if (value instanceof Error) return String(value) + (value.stack ? '\n' + value.stack : '');
	try { return JSON.stringify(value); } catch (e) { return String(value); }
}
var consoleShim = {
	log: function () { out(Array.prototype.map.call(arguments, show).join(' ') + '\n'); },
	error: function () { err(Array.prototype.map.call(arguments, show).join(' ') + '\n'); },
};
consoleShim.info = consoleShim.log;
consoleShim.warn = consoleShim.error;
consoleShim.debug = consoleShim.log;

// ---- process ---------------------------------------------------------------------------------------------------------------
var processShim = { argv: [], exitCode: 0, env: {}, exit: function (code) { $.exit(code === undefined ? (processShim.exitCode || 0) : code); } };

// ---- timers: a queue, driven by the main loop ------------------------------------------------------------------------------
var timers = [], timerSeq = 0;
function addTimer(fn, ms, args) {
	var t = { id: ++timerSeq, at: Date.now() + (ms > 0 ? ms : 0), seq: timerSeq, fn: fn, args: args || [] };
	timers.push(t);
	return t;
}
function setTimeoutShim(fn, ms) { return addTimer(fn, ms, Array.prototype.slice.call(arguments, 2)); }
function setImmediateShim(fn) { return addTimer(fn, -1, Array.prototype.slice.call(arguments, 1)); }
function clearTimer(t) { var i = timers.indexOf(t); if (i >= 0) timers.splice(i, 1); }

// ---- assert ----------------------------------------------------------------------------------------------------------------
function AssertionError(message) {
	var e = new Error(message);
	e.name = 'AssertionError';
	return e;
}
function deepEq(a, b) {
	if (a == b) return true; // node's legacy deepEqual compares primitives with ==
	if (typeof a !== 'object' || typeof b !== 'object' || a === null || b === null) return false;
	if (Array.isArray(a) !== Array.isArray(b)) return false;
	var ka = Object.keys(a), kb = Object.keys(b);
	if (ka.length !== kb.length) return false;
	for (var i = 0; i < ka.length; i++) {
		if (!Object.prototype.hasOwnProperty.call(b, ka[i]) || !deepEq(a[ka[i]], b[ka[i]])) return false;
	}
	return true;
}
function assertShim(value, message) { if (!value) throw AssertionError(message === undefined ? 'The expression evaluated to a falsy value' : (message instanceof Error ? message.message : message)); }
assertShim.ok = assertShim;
assertShim.equal = function (a, b, message) { if (!(a == b)) throw AssertionError(message || ('Expected values to be loosely equal:\n' + show(a) + '\n\nshould equal\n\n' + show(b))); };
assertShim.notEqual = function (a, b, message) { if (a == b) throw AssertionError(message || ('Expected "actual" to be loosely unequal to: ' + show(b))); };
assertShim.strictEqual = function (a, b, message) { if (a !== b) throw AssertionError(message || ('Expected values to be strictly equal:\n' + show(a) + '\n\nshould equal\n\n' + show(b))); };
assertShim.notStrictEqual = function (a, b, message) { if (a === b) throw AssertionError(message || ('Expected "actual" to be strictly unequal to: ' + show(b))); };
assertShim.deepEqual = function (a, b, message) { if (!deepEq(a, b)) throw AssertionError(message || ('Expected values to be loosely deep-equal:\n' + show(a) + '\n\nshould loosely deep-equal\n\n' + show(b))); };
assertShim.deepStrictEqual = assertShim.deepEqual;

// ---- path ------------------------------------------------------------------------------------------------------------------
function normalize(p) {
	var abs = p.charAt(0) === '/', parts = [];
	p.split('/').forEach(function (s) {
		if (s === '' || s === '.') return;
		if (s === '..') { if (parts.length && parts[parts.length - 1] !== '..') parts.pop(); else if (!abs) parts.push('..'); return; }
		parts.push(s);
	});
	return (abs ? '/' : '') + parts.join('/') || (abs ? '/' : '.');
}
var pathShim = {
	sep: '/',
	join: function () { return normalize(Array.prototype.filter.call(arguments, function (s) { return s !== ''; }).join('/')); },
	resolve: function () {
		var p = '';
		for (var i = arguments.length - 1; i >= 0 && p.charAt(0) !== '/'; i--) if (arguments[i]) p = arguments[i] + (p ? '/' + p : '');
		if (p.charAt(0) !== '/') p = ObjC.unwrap($.NSFileManager.defaultManager.currentDirectoryPath) + '/' + p;
		return normalize(p);
	},
	dirname: function (p) { var i = p.replace(/\/+$/, '').lastIndexOf('/'); return i < 0 ? '.' : (i === 0 ? '/' : p.slice(0, i)); },
	basename: function (p, ext) { var b = p.replace(/\/+$/, '').split('/').pop(); return ext && b.slice(-ext.length) === ext ? b.slice(0, -ext.length) : b; },
	relative: function (from, to) {
		var a = normalize(from).split('/').filter(Boolean), b = normalize(to).split('/').filter(Boolean), i = 0;
		while (i < a.length && i < b.length && a[i] === b[i]) i++;
		return a.slice(i).map(function () { return '..'; }).concat(b.slice(i)).join('/');
	},
};

// ---- fs --------------------------------------------------------------------------------------------------------------------
function Dirent(dir, name) { this.name = name; this._dir = dir; }
Dirent.prototype.isDirectory = function () { return isDirectory(this._dir + '/' + this.name); };
Dirent.prototype.isFile = function () { return !this.isDirectory(); };
function isDirectory(p) {
	var ref = Ref();
	return $.NSFileManager.defaultManager.fileExistsAtPathIsDirectory(p, ref) && ref[0];
}
function enoent(p) { var e = new Error("ENOENT: no such file or directory, open '" + p + "'"); e.code = 'ENOENT'; return e; }
var fsShim = {
	readFileSync: function (p, options) {
		var encoding = typeof options === 'string' ? options : (options && options.encoding) || 'utf8';
		var enc = encoding === 'latin1' || encoding === 'binary' ? $.NSISOLatin1StringEncoding : $.NSUTF8StringEncoding;
		var s = $.NSString.stringWithContentsOfFileEncodingError(p, enc, null);
		if (s === undefined || s === null || ObjC.unwrap(s) === undefined) throw enoent(p);
		return ObjC.unwrap(s);
	},
	existsSync: function (p) { return $.NSFileManager.defaultManager.fileExistsAtPath(p); },
	readdirSync: function (p, options) {
		var list = $.NSFileManager.defaultManager.contentsOfDirectoryAtPathError(p, null);
		if (list === undefined || list === null) throw enoent(p);
		var names = ObjC.deepUnwrap(list).sort();
		return options && options.withFileTypes ? names.map(function (n) { return new Dirent(p, n); }) : names;
	},
};

// ---- URL and URLSearchParams (what the pages under test use) ---------------------------------------------------------------
function formEncode(s) {
	return encodeURIComponent(s).replace(/%20/g, '+').replace(/[!'()~]/g, function (c) { return '%' + c.charCodeAt(0).toString(16).toUpperCase(); });
}
function formDecode(s) {
	s = s.replace(/\+/g, ' ');
	try { return decodeURIComponent(s); } catch (e) { return s; }
}
function URLSearchParamsShim(init) {
	var list = this._list = [];
	var owner = null;
	this._attach = function (url) { owner = url; };
	this._changed = function () { if (owner) owner._setSearch(this.toString()); };
	if (typeof init === 'string') {
		init.replace(/^\?/, '').split('&').forEach(function (pair) {
			if (!pair) return;
			var i = pair.indexOf('=');
			list.push([formDecode(i < 0 ? pair : pair.slice(0, i)), formDecode(i < 0 ? '' : pair.slice(i + 1))]);
		});
	} else if (init && typeof init === 'object') {
		Object.keys(init).forEach(function (k) { list.push([k, String(init[k])]); });
	}
}
URLSearchParamsShim.prototype.get = function (k) { for (var i = 0; i < this._list.length; i++) if (this._list[i][0] === k) return this._list[i][1]; return null; };
URLSearchParamsShim.prototype.getAll = function (k) { return this._list.filter(function (e) { return e[0] === k; }).map(function (e) { return e[1]; }); };
URLSearchParamsShim.prototype.has = function (k) { return this.get(k) !== null; };
URLSearchParamsShim.prototype.append = function (k, v) { this._list.push([String(k), String(v)]); this._changed(); };
URLSearchParamsShim.prototype.set = function (k, v) {
	var done = false;
	this._list = this._list.filter(function (e) { if (e[0] !== k) return true; if (done) return false; e[1] = String(v); done = true; return true; });
	if (!done) this._list.push([String(k), String(v)]);
	this._changed();
};
URLSearchParamsShim.prototype.delete = function (k) { this._list = this._list.filter(function (e) { return e[0] !== k; }); this._changed(); };
URLSearchParamsShim.prototype.forEach = function (fn) { this._list.slice().forEach(function (e) { fn(e[1], e[0]); }); };
URLSearchParamsShim.prototype.toString = function () { return this._list.map(function (e) { return formEncode(e[0]) + '=' + formEncode(e[1]); }).join('&'); };

function URLShim(href, base) {
	var m = /^([a-zA-Z][a-zA-Z0-9+.-]*:)(\/\/[^\/?#]*)?([^?#]*)(\?[^#]*)?(#.*)?$/.exec(String(href));
	if (!m) {
		if (base === undefined) throw new TypeError('Invalid URL: ' + href);
		var b = new URLShim(base), r = /^([^?#]*)(\?[^#]*)?(#.*)?$/.exec(String(href)), p = r[1];
		if (p.slice(0, 2) === '//') { m = /^()(\/\/[^\/]*)(.*)$/.exec(p); m = [null, b.protocol, m[2], m[3], r[2], r[3]]; }
		else {
			if (p === '') p = b.pathname;
			else if (p.charAt(0) !== '/') p = b.pathname.replace(/[^\/]*$/, '') + p;
			m = [null, b.protocol, '//' + b.host, normalize(p) + (/\/$/.test(p) && p !== '/' ? '/' : ''), p === b.pathname && !r[1] && r[2] === undefined ? b.search : r[2], r[3]];
		}
	}
	this.protocol = m[1];
	this.host = (m[2] || '').slice(2);
	this.pathname = m[3] || (m[2] ? '/' : '');
	this.search = m[4] && m[4] !== '?' ? m[4] : '';
	this.hash = m[5] && m[5] !== '#' ? m[5] : '';
	this.searchParams = new URLSearchParamsShim(this.search);
	this.searchParams._attach(this);
}
URLShim.prototype._setSearch = function (s) { this.search = s ? '?' + s : ''; };
Object.defineProperty(URLShim.prototype, 'origin', { get: function () { return this.protocol + '//' + this.host; } });
Object.defineProperty(URLShim.prototype, 'hostname', { get: function () { return this.host.replace(/:\d+$/, ''); } });
Object.defineProperty(URLShim.prototype, 'href', { get: function () { return this.protocol + (this.host ? '//' + this.host : '') + this.pathname + this.search + this.hash; } });
URLShim.prototype.toString = function () { return this.href; };

// ---- vm: a "context" is the object handed in; its properties are the globals of the code run in it -------------------------
// The code runs in a direct eval inside with(context): free names resolve to the context, then to the real globals. `var` and function
// declarations of the code are published on the context as live accessors (a check reads context.positions after the script ran);
// `let`/`const`/`class` stay private to the evaluation, as in a module - a check that must reach them appends
//   this.__evalIn = function (c) { return eval(c); };
// to the script (the same line works under node's vm).
function runInContext(code, context) {
	var run = new Function('__ctx__', '__code__', '__names__',
		'var __r__; with (__ctx__) { __r__ = eval(__code__); }\n'
		+ '__names__.forEach(function (n) { if (n in __ctx__) return; try { eval("if (typeof " + n + " !== \\"undefined\\") Object.defineProperty(__ctx__, n, { configurable: true, enumerable: true, get: function () { return " + n + "; }, set: function (v) { " + n + " = v; } });"); } catch (e) { } });\n'
		+ 'return __r__;');
	// every identifier of the code is a candidate: only those that are a var/function of the evaluation (typeof says so) get published
	var names = [], seen = {};
	String(code).replace(/[A-Za-z_$][\w$]*/g, function (n) { if (!seen[n] && !(n in G)) { seen[n] = 1; names.push(n); } return n; });
	return run.call(context, context, String(code), names);
}
var vmShim = {
	createContext: function (context) { return context || {}; },
	runInContext: runInContext,
	runInNewContext: function (code, context) { return runInContext(code, context || {}); },
};

// ---- modules ---------------------------------------------------------------------------------------------------------------
var moduleCache = {};
var builtins = { fs: fsShim, path: pathShim, vm: vmShim, assert: assertShim };
function makeRequire(dir) {
	return function (name) {
		var bare = name.replace(/^node:/, '');
		if (builtins[bare]) return builtins[bare];
		if (name.charAt(0) !== '.' && name.charAt(0) !== '/') throw new Error("Cannot find module '" + name + "' (js_shim.js provides fs, path, vm, assert and relative files only)");
		return loadModule(pathShim.resolve(dir, name));
	};
}
function loadModule(file) {
	if (moduleCache[file]) return moduleCache[file].exports;
	var module = moduleCache[file] = { exports: {} };
	var source = fsShim.readFileSync(file, 'utf8').replace(/^#!.*/, '');
	var dir = pathShim.dirname(file);
	var fn = new Function('exports', 'require', 'module', '__filename', '__dirname', source);
	fn.call(module.exports, module.exports, makeRequire(dir), module, file, dir);
	return module.exports;
}

// ---- main: run the script, then drive the timers between microtask rounds ---------------------------------------------------
function sleepMs(ms) { $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(ms / 1000)); }

async function drive() {
	for (;;) {
		// every promise reaction queued so far runs before the next timer, as in node (a microtask round per await)
		for (var i = 0; i < 200; i++) await null;
		if (!timers.length) break;
		timers.sort(function (a, b) { return a.at - b.at || a.seq - b.seq; });
		var t = timers.shift(), wait = t.at - Date.now();
		if (wait > 0) sleepMs(wait);
		t.fn.apply(null, t.args);
	}
}

function run(argv) {
	if (!argv || !argv.length) { err('usage: osascript -l JavaScript js_shim.js <script.cjs> [args...]\n'); $.exit(2); }
	var script = pathShim.resolve(String(argv[0]));
	processShim.argv = ['node', script].concat(argv.slice(1).map(String));
	G.console = consoleShim;
	G.process = processShim;
	G.setTimeout = setTimeoutShim;
	G.setImmediate = setImmediateShim;
	G.clearTimeout = G.clearImmediate = clearTimer;
	G.URL = URLShim;
	G.URLSearchParams = URLSearchParamsShim;
	G.AssertionError = AssertionError;
	var finish = function (error) {
		if (error) { err(show(error) + '\n'); $.exit(1); }
		$.exit(processShim.exitCode || 0);
	};
	try {
		loadModule(script);
	} catch (e) {
		finish(e);
	}
	// the microtasks and timers run once this function returns (osascript drains them); the script ends in finish()
	drive().then(function () { finish(null); }, finish);
}
