/* Lineage tab of the asset record (lineage at volume): text filter, origin chips, job and depth selects applied
 * to the map, the impact list and the edge tables; "show more" paging per block; collapsible asset
 * pairs. Inlined by AssetPanes.LineagePane (read once from the classpath). Keep it ASCII. */
(function () {
	function init(root) {
		if (!root || root.getAttribute('data-bound')) return;
		root.setAttribute('data-bound', '1');
		var q = root.querySelector('[data-ftln="q"]'), job = root.querySelector('[data-ftln="job"]'),
			depth = root.querySelector('[data-ftln="depth"]'), count = root.querySelector('[data-ftln="count"]'), off = {};

		// audit D-23: the graph's texts come from the page (data-messages, the bundle in the user's locale)
		var L = {};
		try { L = JSON.parse(root.getAttribute('data-messages') || '{}'); } catch (e) { L = {}; }
		function tr(k) {
			var s = L[k], a = arguments;
			if (s == null) return k;
			if (!/\{\d+\}/.test(s)) return s;
			return s.replace(/''/g, "'").replace(/\{(\d+)\}/g, function (m, i) { var v = a[+i + 1]; return v === undefined ? m : String(v); });
		}
		// audit D-26: a colour written 'var(--ebx-<token>,<fallback>)' is the perspective's (the screen's :root tokens), else the
		// fallback; SVG attributes take no var(), so the drawing resolves it here.
		function themed(v) {
			var m = /^var\((--ebx-[a-z-]+),\s*([^)]+)\)$/.exec(v);
			if (!m) return v;
			try { var s = getComputedStyle(document.documentElement).getPropertyValue(m[1]).trim(); return s || m[2]; } catch (e) { return m[2]; }
		}
		function fmt(key, a, b) {
			return (root.getAttribute('data-label-' + key) || '').split('{0}').join(a).split('{1}').join(b);
		}
		function textOk(el, term) {
			return !term || (el.getAttribute('data-q') || '').indexOf(term) >= 0;
		}
		function linkOk(link) {
			var p = (link || '').split('|');
			if (off[p[0]]) return false;
			return !job || !job.value || p[1] === job.value;
		}
		function linksOk(list) {
			var l = (list || '').split(' ');
			for (var i = 0; i < l.length; i++) if (l[i] && linkOk(l[i])) return true;
			return false;
		}
		function filtering() {
			if ((q && q.value.trim()) || (job && job.value)) return true;
			for (var k in off) if (off[k]) return true;
			return false;
		}
		function matches(item, term, stats) {
			if (item.tagName === 'TBODY') {
				var rows = item.querySelectorAll('tr[data-q]'), n = 0;
				for (var i = 0; i < rows.length; i++) {
					var ok = textOk(rows[i], term) && linkOk(rows[i].getAttribute('data-link'));
					rows[i].hidden = !ok;
					if (ok) n++;
				}
				stats.links += rows.length;
				stats.shown += n;
				var label = item.querySelector('[data-n]');
				if (label) label.textContent = fmt('links', n === rows.length ? n : n + '/' + rows.length);
				return n > 0;
			}
			if (item.hasAttribute('data-depth')) return textOk(item, term) && (!depth || +item.getAttribute('data-depth') <= +depth.value);
			return textOk(item, term) && linksOk(item.getAttribute('data-links'));
		}
		function apply() {
			var term = q ? q.value.trim().toLowerCase() : '', stats = { links: 0, shown: 0 };
			root.classList.toggle('ftln-searching', !!term);
			var pages = root.querySelectorAll('.ftln-page');
			for (var p = 0; p < pages.length; p++) {
				var page = pages[p], size = +page.getAttribute('data-page') || 50,
					limit = +page.getAttribute('data-limit') || size, items = page.querySelectorAll('[data-item]'), n = 0;
				for (var i = 0; i < items.length; i++) {
					var ok = matches(items[i], term, stats);
					if (ok) n++;
					items[i].hidden = !ok || n > limit;
				}
				var more = page.querySelector('.ftln-more'), rest = n - Math.min(n, limit);
				if (more) {
					more.hidden = rest <= 0;
					more.textContent = fmt('more', Math.min(rest, size), rest);
				}
				var total = page.querySelector('summary [data-n]');
				if (total) total.textContent = n === items.length ? n : n + '/' + items.length;
				if (page.tagName === 'DETAILS') {
					page.hidden = n === 0;
					if (term && n > 0) page.open = true;
				}
				var none = page.querySelector('[data-nomatch]');
				if (none) none.hidden = n > 0 || items.length === 0;
			}
			if (count) count.textContent = filtering() ? fmt('shown', stats.shown, stats.links) : '';
			if (graph) drawGraph();
		}

		// Progressive enhancement: the server-rendered tables remain the accessible fallback.
		var graph, viewport, canvas, status, expanded = false, zoom = 1;
		var edgeRows = Array.prototype.slice.call(root.querySelectorAll('.ftln-edges tr[data-link]'));
		function element(tag, parent, text) {
			var el = document.createElement(tag);
			if (text !== undefined) el.textContent = text;
			parent.appendChild(el); return el;
		}
		function drawGraph() {
			canvas.textContent = '';
			var term = q ? q.value.trim().toLowerCase() : '';
			var selected = edgeRows.filter(function (r) { return textOk(r, term) && linkOk(r.getAttribute('data-link')); });
			status.textContent = tr('matching', selected.length);
			if (!selected.length) { element('p', canvas, tr('none')); return; }
			var groups = {};
			selected.slice(0, 200).forEach(function (r) {
				var c = r.cells, from = c[0].textContent, to = c[2].textContent;
				var fa = r.getAttribute('data-from-asset') || from, ta = r.getAttribute('data-to-asset') || to;
				var key = JSON.stringify([fa, ta]);
				if (!groups[key]) groups[key] = {from: fa, to: ta, rows: []};
				groups[key].rows.push({from: from, to: to, transformation: c[3].textContent, job: c[4].textContent, origin: (r.getAttribute('data-link') || '').split('|')[0]});
			});
			if (selected.length > 200) element('p', canvas, tr('first200'));
			Object.keys(groups).forEach(function (key) {
				var g = groups[key], panel = element('section', canvas), height = expanded ? 65 + g.rows.length * 48 : 112;
				panel.style.cssText = 'margin:14px 0;border:1px solid #dce5ea;border-radius:12px;background:#f8fbfc;overflow:hidden';
				var svg = document.createElementNS('http://www.w3.org/2000/svg','svg');
				svg.setAttribute('viewBox', '0 0 1000 ' + height); svg.setAttribute('width','100%'); svg.setAttribute('role','group'); svg.setAttribute('aria-label',tr('edgeTo', g.from, g.to)); panel.appendChild(svg);
				function shape(tag, attrs, text) {
					var node = document.createElementNS(svg.namespaceURI,tag);
					Object.keys(attrs).forEach(function (k) { node.setAttribute(k,attrs[k]); });
					if (text !== undefined) node.textContent=text;
					svg.appendChild(node); return node;
				}
				shape('rect',{x:12,y:12,width:355,height:height-24,rx:9,fill:'#fff',stroke:'#c7d7df'});
				shape('rect',{x:633,y:12,width:355,height:height-24,rx:9,fill:'#fff',stroke:themed('var(--ebx-main-ink,#16809a)')});
				[g.from,g.to].forEach(function (name,i) {
					var t=shape('text',{x:i?649:28,y:37,fill:themed('var(--ebx-main-ink,#16546a)'),'font-size':14,'font-weight':'bold'},name.length>43?name.slice(0,40)+'...':name);
					var title=document.createElementNS(svg.namespaceURI,'title');title.textContent=name;t.appendChild(title);
				});
				var items=expanded?g.rows:[{from:tr('columnMappings', g.rows.length),to:tr('expandToInspect'),origin:g.rows.every(function(r){return r.origin==='DECLARED';})?'DECLARED':'MIXED',transformation:'',job:''}];
				items.forEach(function (r,i) {
					var y=76+i*48, path=shape('path',{d:'M 368 '+y+' C 470 '+y+', 530 '+(y+12)+', 626 '+(y+12),fill:'none',stroke:themed('var(--ebx-main-ink,#268ca5)'),'stroke-width':2,'stroke-dasharray':r.origin==='DECLARED'?'7 5':'none',tabindex:0,role:'button','aria-label':tr('edgeTo', r.from, r.to)+'; '+r.origin+'; '+r.transformation});
					shape('path',{d:'M 619 '+(y+7)+' L 627 '+(y+12)+' L 619 '+(y+17),fill:'none',stroke:themed('var(--ebx-main-ink,#268ca5)'),'stroke-width':2});
					var title=document.createElementNS(svg.namespaceURI,'title');title.textContent=r.origin+' | '+r.transformation+' | '+r.job;path.appendChild(title);
					function highlight(){Array.prototype.forEach.call(svg.querySelectorAll('path[role]'),function(p){p.style.opacity=p===path?'1':'.2';});status.textContent=r.from+' -> '+r.to+' | '+r.transformation+' | '+r.job+' | '+r.origin;}
					path.addEventListener('click',highlight);path.addEventListener('focus',highlight);
					path.addEventListener('keydown',function(e){if(e.key==='Enter'||e.key===' '){e.preventDefault();highlight();}});
					[r.from,r.to].forEach(function(value,j){var short=expanded?value.replace((j?g.to:g.from)+'.',''):value;var t=shape('text',{x:j?649:28,y:y+4,fill:'#254454','font-size':13,tabindex:0,role:'button'},short.length>43?short.slice(0,40)+'...':short);t.addEventListener('click',highlight);t.addEventListener('focus',highlight);var tip=document.createElementNS(svg.namespaceURI,'title');tip.textContent=value;t.appendChild(tip);});
				});
			});
			canvas.style.width = (zoom * 100) + '%';
		}
		if (edgeRows.length) {
			graph = document.createElement('div');
			var anchor=root.querySelector('.ftas-map');root.insertBefore(graph,anchor);
			var controls=element('div',graph);controls.style.cssText='display:flex;gap:8px;flex-wrap:wrap;margin:12px 0';
			function button(label, action){var b=element('button',controls,label);b.type='button';b.style.cssText='padding:8px 14px;border:1px solid #b7ccd5;border-radius:6px;background:white;color:var(--ebx-main-ink,#145269);cursor:pointer';b.addEventListener('click',action);return b;}
			var details=Array.prototype.slice.call(root.children).filter(function(el){return el.classList.contains('ftln-page') || el.classList.contains('ftas-subtitle');});
			var graphButton=button(tr('graph'),function(){viewport.hidden=false;details.forEach(function(el){el.hidden=true;});graphButton.setAttribute('aria-pressed','true');detailsButton.setAttribute('aria-pressed','false');});
			var detailsButton=button(tr('details'),function(){viewport.hidden=true;details.forEach(function(el){el.hidden=false;});graphButton.setAttribute('aria-pressed','false');detailsButton.setAttribute('aria-pressed','true');});
			button(tr('expandCollapse'),function(){expanded=!expanded;this.setAttribute('aria-pressed',String(expanded));drawGraph();});
			button(tr('zoomIn'),function(){zoom=Math.min(3,zoom+.25);drawGraph();});button(tr('zoomOut'),function(){zoom=Math.max(1,zoom-.25);drawGraph();});button(tr('fit'),function(){zoom=1;drawGraph();viewport.scrollLeft=0;});
			status=element('p',graph);status.setAttribute('role','status');status.style.cssText='font-size:12px;color:#536675';
			viewport=element('div',graph);viewport.style.cssText='overflow:auto;max-height:650px';canvas=element('div',viewport);
			details.forEach(function(el){el.hidden=true;});graphButton.setAttribute('aria-pressed','true');detailsButton.setAttribute('aria-pressed','false');
		}

		if (q) q.addEventListener('input', apply);
		if (job) job.addEventListener('change', apply);
		if (depth) depth.addEventListener('change', apply);
		root.addEventListener('click', function (event) {
			var target = event.target;
			if (!target || !target.closest) return;
			var chip = target.closest('[data-origin]');
			if (chip) {
				var origin = chip.getAttribute('data-origin');
				off[origin] = !off[origin];
				chip.classList.toggle('is-on', !off[origin]);
				chip.setAttribute('aria-pressed', String(!off[origin]));
				apply();
				return;
			}
			var more = target.closest('.ftln-more');
			if (more) {
				var page = more.closest('.ftln-page'), size = +page.getAttribute('data-page') || 50;
				page.setAttribute('data-limit', (+page.getAttribute('data-limit') || size) + size);
				apply();
				return;
			}
			var head = target.closest('.ftln-pair-head');
			if (head && !target.closest('a')) head.parentNode.classList.toggle('ftln-collapsed');
		});
		apply();
	}

	var roots = document.querySelectorAll('.ftln');
	for (var i = 0; i < roots.length; i++) init(roots[i]);
})();
