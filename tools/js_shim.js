// Runs a node-style test script (CommonJS, fs/path/vm/assert/process.argv) with macOS's JavaScriptCore, for a machine without `node`.
//   osascript -l JavaScript tools/js_shim.js <script.cjs> [args...]       (tools/run_js.sh picks this or node)
// It is NOT a node: it provides only what the checks use (require of fs, path, vm, assert and relative files; process.argv/exitCode/exit;
// console; timers; URL and URLSearchParams; a vm whose "context" is the object handed in). A check that needs more fails with a
// ReferenceError or a message, never with a silent pass. The exit status is the check's: 0 when it passes, 1 when it throws or sets
// process.exitCode, process.exit(n) as written.
// It uses NO direct eval: under osascript the global `eval` (and `Function`) may be functions of the host, not the engine's own, and a
// call to such an `eval` runs in the global scope, whatever surrounds it (see the vm section).
ObjC.import('Foundation');
ObjC.import('stdlib');
ObjC.import('JavaScriptCore');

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
// the value vm hands back for a script whose completion value it cannot give (see the vm section): an assertion on it is refused
function given(a, b) { if (a === NO_VALUE || b === NO_VALUE) throw new Error(NO_VALUE_MESSAGE); }
function assertShim(value, message) { given(value); if (!value) throw AssertionError(message === undefined ? 'The expression evaluated to a falsy value' : (message instanceof Error ? message.message : message)); }
assertShim.ok = assertShim;
assertShim.equal = function (a, b, message) { given(a, b); if (!(a == b)) throw AssertionError(message || ('Expected values to be loosely equal:\n' + show(a) + '\n\nshould equal\n\n' + show(b))); };
assertShim.notEqual = function (a, b, message) { given(a, b); if (a == b) throw AssertionError(message || ('Expected "actual" to be loosely unequal to: ' + show(b))); };
assertShim.strictEqual = function (a, b, message) { given(a, b); if (a !== b) throw AssertionError(message || ('Expected values to be strictly equal:\n' + show(a) + '\n\nshould equal\n\n' + show(b))); };
assertShim.notStrictEqual = function (a, b, message) { given(a, b); if (a === b) throw AssertionError(message || ('Expected "actual" to be strictly unequal to: ' + show(b))); };
assertShim.deepEqual = function (a, b, message) { given(a, b); if (!deepEq(a, b)) throw AssertionError(message || ('Expected values to be loosely deep-equal:\n' + show(a) + '\n\nshould loosely deep-equal\n\n' + show(b))); };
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
// The script is compiled as the body of a function that sits inside with(context): its free names resolve to its own declarations,
// then to the context, then to the real globals. Its `var` and function declarations are published on the context as live accessors
// once it has run (a check reads context.positions after the script ran); `let`/`const`/`class` stay private to the evaluation, as
// in a module - a check that must reach them appends
//   this.__evalIn = function (c) { return eval(c); };
// to the script (the same line works under node's vm).
//
// Why no direct eval (until 2026-11 this was `with (context) { eval(code) }`): on macOS 27.2.1 the `eval` osascript gives a script
// is a function of the host (eval.name is '', eval.length 0; the same for `Function`), so `eval(x)` is never the engine's direct
// eval: it runs x in the global scope and sees neither the with(context) around it nor a local variable. What follows from that:
//   - the line above is recognised as written (spaces and the parameter's name are free) and served by this file: the text it is
//     given runs in the script's scope, through accessors on every name of the script. Any other eval() in a script run here throws;
//   - the value returned is the script's when the script is ONE expression (`a + b`, a call); for a script of several statements
//     the completion value cannot be had, and what is returned throws at any use (NO_VALUE) instead of reading as undefined;
//   - the script is first parsed as a script, unrun, in a scratch JavaScriptCore context, so that what node refuses (a `return`
//     outside a function, a redeclared `let`) is refused here too although a function body would take it.
// Known differences, all on the loud side or as before: a name that this file itself defines globally (`run`, `show`, `timers`...)
// is not published; a script's `var` left undefined is not published; a name of the script that holds nothing is a ReferenceError
// under `typeof` inside __evalIn.
var EngineFunction = (function () { }).constructor; // the engine's own Function constructor, whatever the global `Function` is
var BLANK = '(?:\\s+|\\/\\/[^\\n]*(?:\\n|$)|\\/\\*[\\s\\S]*?\\*\\/)';
var STRICT_SCRIPT = new RegExp('^' + BLANK + '*([\'"])use strict\\1');
var LEADING_BLANK = new RegExp('^' + BLANK + '+');
var NOT_AN_EXPRESSION = /^(?:\{|function\b|class\b|async\s+function\b|let\s*\[)/; // what an expression statement cannot start with
var EVAL_IN_LINE = /\bthis\s*\.\s*__evalIn\s*=\s*function\s*\(\s*([A-Za-z_$][\w$]*)\s*\)\s*\{\s*return\s+eval\s*\(\s*\1\s*\)\s*;?\s*\}/;
var SYNTAX_OK = 'js-shim-syntax-ok';
var NO_VALUE_MESSAGE = 'js_shim.js: vm gives the value of a script only when the script is one expression. This one is several statements: '
	+ 'its completion value cannot be had under osascript (no direct eval, see the vm section of tools/js_shim.js). Read a variable from the context, or run the check with node.';
var NO_VALUE = (function () {
	var refuse = function () { throw new Error(NO_VALUE_MESSAGE); }, traps = {};
	['get', 'set', 'has', 'apply', 'construct', 'ownKeys', 'getOwnPropertyDescriptor', 'defineProperty', 'deleteProperty',
		'getPrototypeOf', 'setPrototypeOf', 'isExtensible', 'preventExtensions'].forEach(function (trap) { traps[trap] = refuse; });
	return new Proxy(function () { }, traps);
})();
function noEval() {
	throw new Error('js_shim.js: eval() inside a script run through vm is not available under osascript (its eval is not the engine\'s direct eval). '
		+ 'The one form served is the line   this.__evalIn = function (c) { return eval(c); };   appended to the script; or run the check with node.');
}

// Parses the text as a script without running it: in a context of its own, behind a throw. Declarations are instantiated there, nothing else.
function checkScriptSyntax(code, strict) {
	var scratch = $.JSContext.alloc.init;
	scratch.evaluateScript((strict ? '"use strict";' : '') + 'throw "' + SYNTAX_OK + '";' + code);
	var thrown = scratch.exception;
	var text = thrown && !thrown.isNil() ? String(ObjC.unwrap(thrown.description)) : '(no answer from the scratch context)';
	if (text === SYNTAX_OK) return;
	if (!/^SyntaxError\b/.test(text)) throw new Error('js_shim.js: the script given to vm could not be parsed: ' + text);
	var line = 0;
	try { line = thrown.objectForKeyedSubscript('line').toInt32; } catch (e) { }
	throw new SyntaxError(text.replace(/^SyntaxError:\s*/, '') + (line ? ' (line ' + line + ' of the script given to vm)' : ''));
}

// The three closures that reach one name from inside the script's scope: what typeof says, its value, an assignment.
function closuresOf(name) {
	return '["' + name + '",function(){return typeof ' + name + ';},function(){return ' + name + ';},function(__jsShimValue__){' + name + '=__jsShimValue__;}]';
}
var usableNames = { sloppy: Object.create(null), strict: Object.create(null) };
function usableName(name, strict) {
	var known = usableNames[strict ? 'strict' : 'sloppy'];
	if (known[name] === undefined) {
		// a reserved word (or `eval`, `arguments`, which mean something else inside a closure) is not a name of the script
		if (name === 'eval' || name === 'arguments') known[name] = false;
		else try { EngineFunction((strict ? '"use strict";' : '') + 'return ' + closuresOf(name) + ';'); known[name] = true; } catch (e) { known[name] = false; }
	}
	return known[name];
}
function namesOf(code, strict) {
	var names = [], seen = Object.create(null);
	code.replace(/[A-Za-z_$][\w$]*/g, function (n) { if (!seen[n]) { seen[n] = 1; if (usableName(n, strict)) names.push(n); } return n; });
	return names;
}
// `body` becomes a function inside with(context) { with(scope) { ... } }: `this` is the context; `eval` is noEval for the code.
function compileIn(body, strict) {
	return EngineFunction('__jsShimWith__', '__jsShimScope__', '__jsShimHook__', 'eval', '__jsShimEvalIn__',
		'with (__jsShimWith__) { with (__jsShimScope__) { return (function () { ' + (strict ? '"use strict"; ' : '') + body + '\n}).call(this); } }');
}
// The function that returns the value of the text when the text is one expression, null when it is statements.
function compileExpression(code, strict) {
	var text = code.replace(/;\s*$/, '');
	if (NOT_AN_EXPRESSION.test(text.replace(LEADING_BLANK, ''))) return null;
	try { return compileIn('return (\n' + text + '\n);', strict); } catch (e) { if (e instanceof SyntaxError) return null; throw e; }
}

function runInContext(code, context) {
	code = String(code);
	if (context === null || (typeof context !== 'object' && typeof context !== 'function')) throw new TypeError('js_shim.js: vm needs an object as its context');
	var strict = STRICT_SCRIPT.test(code);
	checkScriptSyntax(code, strict);
	var source = code.replace(EVAL_IN_LINE, 'this.__evalIn = __jsShimEvalIn__');
	// with(context), except while `hidden`: then a name resolves to the script's own declaration or to a real global, never to the context
	var hidden = false;
	var scoped = new Proxy(context, { has: function (target, key) { return !hidden && key in target; } });
	var nothing = Object.create(null);

	var expression = compileExpression(source, strict);
	if (expression) return expression.call(context, scoped, nothing, null, noEval, noEval);

	var all = namesOf(source, strict);
	var candidates = all.filter(function (n) { return !(n in G); }); // as before: a name the real globals already have is never published
	var scope = Object.create(null), lexical = Object.create(null), declared = Object.create(null), own = Object.prototype.hasOwnProperty;
	// first statement of the script: its declarations exist (function declarations hold their function, `var`s undefined, let/const/class not yet)
	function hook(entries) {
		entries.forEach(function (e) { scope[e[0]] = e; });
		hidden = true;
		try {
			all.forEach(function (n) {
				var e = scope[n];
				try { if (e[1]() !== 'undefined') return; } catch (notYet) { lexical[n] = true; return; } // typeof throws only on a let/const/class before its line
				if (!(n in context) || n in G) return;
				// The context already has a value under this name. If the script declares it (`var n;`), the declaration takes that value,
				// as a `var` of a node script does with an existing global. Declared or not: an assignment tells (hidden, it cannot reach the context).
				try { e[3](context[n]); } catch (undeclaredInStrictCode) { return; }
				if (own.call(G, n)) delete G[n]; // undeclared: sloppy code just made a global of it
				else declared[n] = true;
			});
		} finally { hidden = false; }
	}
	var inScope = null;
	function evalIn(text) {
		text = String(text);
		var textStrict = strict || STRICT_SCRIPT.test(text);
		checkScriptSyntax(text, textStrict);
		if (inScope === null) {
			inScope = Object.create(null);
			all.forEach(function (n) { Object.defineProperty(inScope, n, { configurable: true, enumerable: true, get: scope[n][2], set: scope[n][3] }); });
		}
		var one = compileExpression(text, textStrict);
		if (one) return one.call(context, scoped, inScope, null, noEval, noEval);
		compileIn(text, textStrict).call(context, scoped, inScope, null, noEval, noEval);
		return NO_VALUE;
	}
	compileIn('__jsShimHook__([' + all.map(closuresOf).join(',') + ']);' + source, strict).call(context, scoped, nothing, hook, noEval, evalIn);
	// publish what the script declared with `var` or `function`: the accessors read and write the script's own variable
	hidden = true;
	try {
		candidates.forEach(function (n) {
			var e = scope[n];
			if (lexical[n] || !(declared[n] || e[1]() !== 'undefined')) return;
			Object.defineProperty(context, n, { configurable: true, enumerable: true, get: e[2], set: e[3] });
		});
	} finally { hidden = false; }
	return NO_VALUE;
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
