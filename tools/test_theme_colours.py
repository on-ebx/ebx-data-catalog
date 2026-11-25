#!/usr/bin/env python3
"""Audit D-26 (theme): no brand colour of the module outside a var(--ebx-…) fallback.

The screens follow the colours of the perspective that displays them: every brand, header, button, table, focus and
selection colour is written var(--ebx-<token>, <the module's own colour>) (or, in a script that draws SVG,
'var(--ebx-<token>,<colour>)' handed to its resolver), so a screen without a theme looks as before. This scan fails
when one of the module's brand colours appears anywhere else in src/main (stylesheets, pages, scripts, Java), or a
brand-tinted rgba() is written by hand instead of color-mix() over the token.

Colours that carry a meaning stay fixed and are not brand colours here: success / warning / error / info, the lineage
origins (declared, observed, structural, mixed, unknown) and directions (up, down, in, out), platform badges, the Home
areas, sensitivity and tag chips. The few places where such a colour happens to equal a brand colour are listed in
ALLOWED, with the reason.

    python3 tools/test_theme_colours.py [module directory]
"""
import os
import re
import sys

BRAND = set('''
#0e6f8f #0e6580 #0e7490 #155e70 #12506a #0b5872 #087f8c #146f80 #28768b #16809a #268ca5 #16546a #145269
#b9dce4 #edf8fa #e6f3f7 #9ccbdc #cfe3ea #f3f9fb #f5fafc #9cc7d6 #cfe6ef #d6e9f0 #e1f4f7
#684bc0 #5a3eb0 #59447a #7e22ce #7614df #5535be #5224a6 #3c4cb1 #652ab5 #5433a0 #4b3285 #513888 #6b3bb4
#7752a3 #67539a #6266b1 #a751c9 #7a5599 #aa54c4 #725dd2 #4257a1 #655080 #6a58a2 #654b8c #665080 #67518b
#9572cd #9871d4 #9973d8 #7d3cc8 #a488d1 #a483d7 #a797bd #b3a0d0 #8e79ba
#f0eefa #cdc3ee #f4f0fa #f3f1fa #f5f2fb #f3effa #f0edf9 #f0eafb #d9d2f2 #e4defa #eee9f5 #f2eefa #eae4f5 #f0e9fc
'''.split())
BRAND_RGB = ['104,75,192', '149,114,205', '69,35,131']

# (file name, exact snippet): a colour that equals a brand colour but means something, kept fixed on purpose
ALLOWED = [
    ('explorer.css', '.ftcx-pf-ebx{background:#f0eefa;color:#684bc0;border-color:#cdc3ee}'),  # the EBX platform badge
    ('record-form.css', '.ftdc-dir-in{background:#e6f3f7;color:#0e6f8f;border-color:#9ccbdc}'),  # direction "in" of a flow
    ('home.css', '--marketplace:#0e7490'),  # the Home's area colours
    ('home.css', '--catalog:#7e22ce'),
    ('radial-lineage.html', '--observed-bg:#f0eefa'),  # lineage origin "observed"
    ('radial-lineage.html', '--observed-border:#cdc3ee'),
    ('attribute-lineage.html', '--observed-bg:#f0eefa'),
    ('attribute-lineage.html', '--observed-border:#cdc3ee'),
]

# audit D2-14: in these files NO colour literal at all stands outside a var(--token, #hex) fallback
STRICT = ['FormHtml.java', 'CatalogHomeUserService.java', 'radial-lineage.js']
ANY_VAR = re.compile(r"var\(--[a-z0-9-]+,\s*$")

HEX = re.compile(r'#[0-9a-fA-F]{6}\b|#[0-9a-fA-F]{3}\b')
IN_VAR = re.compile(r"var\(--ebx-[a-z-]+,\s*$")


def scan(module):
    problems = []
    used = set()
    for base, _, names in os.walk(os.path.join(module, 'src', 'main')):
        for name in names:
            if not name.endswith(('.css', '.html', '.js', '.java')):
                continue
            path = os.path.join(base, name)
            text = open(path, encoding='utf-8').read()
            for file_name, snippet in ALLOWED:
                if name == file_name and snippet in text.replace(' ', '').replace('\t', ''):
                    used.add((file_name, snippet))
            compact = text
            for file_name, snippet in ALLOWED:
                if name == file_name:
                    compact = re.sub(r'\s*'.join(re.escape(c) for c in snippet if not c.isspace()), '', compact)
            for m in HEX.finditer(compact):
                literal = m.group(0).lower()
                if literal in BRAND and not IN_VAR.search(compact[max(0, m.start() - 40):m.start()]):
                    line = compact.count('\n', 0, m.start()) + 1
                    problems.append('%s:%d: brand colour %s outside a var(--ebx-…) fallback' % (os.path.relpath(path, module), line, literal))
            for rgb in BRAND_RGB:
                for m in re.finditer(r'rgba?\(\s*' + rgb.replace(',', r'\s*,\s*') + r'\s*[,)]', compact):
                    line = compact.count('\n', 0, m.start()) + 1
                    problems.append('%s:%d: brand rgba(%s) written by hand (use color-mix over the token)' % (os.path.relpath(path, module), line, rgb))
    problems.extend(scan_strict(module))
    for entry in ALLOWED:
        if entry not in used:
            problems.append('ALLOWED entry no longer found (remove it): %s %s' % entry)
    return problems


def scan_strict(module):
    problems = []
    found = set()
    for base, _, names in os.walk(os.path.join(module, 'src', 'main')):
        for name in names:
            if name not in STRICT:
                continue
            found.add(name)
            path = os.path.join(base, name)
            text = open(path, encoding='utf-8').read()
            for m in HEX.finditer(text):
                if not ANY_VAR.search(text[max(0, m.start() - 40):m.start()]):
                    line = text.count('\n', 0, m.start()) + 1
                    problems.append('%s:%d: colour %s outside var(--token, fallback)' % (os.path.relpath(path, module), line, m.group(0)))
            for m in re.finditer(r'rgba?\(', text):
                line = text.count('\n', 0, m.start()) + 1
                problems.append('%s:%d: rgb()/rgba() literal (use var(--token, fallback) or color-mix)' % (os.path.relpath(path, module), line))
    for name in STRICT:
        if name not in found:
            problems.append('strict file not found: ' + name)
    return problems


def main():
    module = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'ebx-data-catalog')
    problems = scan(module)
    for p in problems:
        print('FAIL: ' + p)
    if problems:
        return 1
    print('PASS: theme colours (no brand colour outside a var(--ebx-…) fallback)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
