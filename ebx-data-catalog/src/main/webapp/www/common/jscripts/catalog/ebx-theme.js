/*
 * Audit D-26 (theme): the colours of the perspective, for a page of the module that cannot inherit the tokens of the
 * screen around it - the radial and attribute lineage pages (an iframe of the journey pane: data-ebx-theme on the
 * iframe, like data-messages) and the help page (a new tab: the theme query parameter of its link). Both carry what
 * ThemeTokens.declarations() writes: "--ebx-main:#0f766e;--ebx-main-text:#ffffff;...". Only the module's token names
 * and plain colours (#rgb, #rrggbb, rgb(r,g,b), a colour name) are applied; anything else is ignored, and the page
 * keeps its own colours (the var() fallbacks). Loaded before the page's own script.
 */
(function () {
	var NAMES = ['--ebx-main', '--ebx-main-text', '--ebx-main-ink', '--ebx-focus', '--ebx-header', '--ebx-header-text', '--ebx-second-header', '--ebx-button',
		'--ebx-button-text', '--ebx-table-header', '--ebx-table-odd', '--ebx-table-even', '--ebx-table-border', '--ebx-selection'];
	var COLOUR = /^(#[0-9a-f]{3}|#[0-9a-f]{6}|rgb\(\d{1,3},\d{1,3},\d{1,3}\)|[a-z]{3,20})$/;

	function supported(value) {
		try { return typeof CSS === 'undefined' || !CSS.supports || CSS.supports('color', value); } catch (e) { return false; }
	}

	/* "--ebx-main:#0f766e;..." to {name: value}, keeping only known names and plain colours. */
	function parse(text) {
		var out = {};
		String(text || '').slice(0, 2000).split(';').forEach(function (declaration) {
			var colon = declaration.indexOf(':');
			if (colon < 0) return;
			var name = declaration.slice(0, colon).trim(), value = declaration.slice(colon + 1).replace(/\s+/g, '').toLowerCase();
			if (NAMES.indexOf(name) >= 0 && COLOUR.test(value) && supported(value)) out[name] = value;
		});
		return out;
	}

	function source() {
		try {
			var frame = window.frameElement;
			if (frame && frame.getAttribute('data-ebx-theme')) return frame.getAttribute('data-ebx-theme');
		} catch (e) { /* another origin: no tokens from the frame */ }
		try { return new URLSearchParams(window.location.search).get('theme') || ''; } catch (e) { return ''; }
	}

	var tokens = parse(source()), root = document.documentElement;
	Object.keys(tokens).forEach(function (name) { root.style.setProperty(name, tokens[name]); });
	/* About page: the help pages carry the module version of the link that opened them ("version" parameter) in their top bar. */
	function version() {
		try {
			var value = new URLSearchParams(window.location.search).get('version') || '';
			var target = document.getElementById('help-version');
			if (target && /^[A-Za-z0-9._+-]{1,60}$/.test(value)) target.textContent = value;
		} catch (e) { /* no version shown */ }
	}
	version();
	window.ebxThemeTokens = { parse: parse, applied: tokens };
})();
