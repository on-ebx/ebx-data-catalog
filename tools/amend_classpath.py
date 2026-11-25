#!/usr/bin/env python3
"""Amends an Eclipse .classpath so that the pinned jars come BEFORE the server project (audit X3-08). Usage: amend_classpath.py <.classpath> <jar name>...
One <classpathentry kind="lib" path="src/main/webapp/WEB-INF/lib/<jar>"/> per jar, placed before the entry of the project /ebx-ps-fasttrack-server (else before
the output entry); a lib entry of WEB-INF/lib naming another version of the same artifact is removed; every other entry is untouched. Idempotent.
Prints one line saying what was added or removed; exit 0 whether or not it changed anything. The caller makes the backup (exit code 10 = changed)."""
import re
import sys

PREFIX = "src/main/webapp/WEB-INF/lib/"


def artifact(name):
    return re.sub(r"-[0-9][0-9A-Za-z.]*\.jar$", ".jar", name)


def main():
    path, jars = sys.argv[1], sys.argv[2:]
    original = open(path, encoding="utf-8").read()
    lines = original.split("\n")
    wanted = {artifact(j): j for j in jars}
    kept, removed = [], []
    for line in lines:
        m = re.search(r'kind="lib"\s+path="' + re.escape(PREFIX) + r'([^"]+)"', line)
        if m:
            name = m.group(1)
            if name in jars or (artifact(name) in wanted and name != wanted[artifact(name)]):
                (removed if name not in jars else []).append(name)
                continue
        kept.append(line)
    entries = ['\t<classpathentry kind="lib" path="%s%s"/>' % (PREFIX, j) for j in jars]
    at = next((i for i, l in enumerate(kept) if 'path="/ebx-ps-fasttrack-server"' in l), None)
    if at is None:
        at = next((i for i, l in enumerate(kept) if 'kind="output"' in l), None)
    if at is None:
        print("classpath: no server project or output entry found in %s: left as it is" % path)
        return 0
    result = "\n".join(kept[:at] + entries + kept[at:])
    if result == original:
        print("classpath: %s already lists the %d pinned jars before the server project" % (path, len(jars)))
        return 0
    open(path, "w", encoding="utf-8").write(result)
    print("classpath: %s amended: %d pinned lib entr%s before the server project%s" % (
        path, len(jars), "y" if len(jars) == 1 else "ies", ("; removed other versions: " + ", ".join(removed)) if removed else ""))
    return 10


if __name__ == "__main__":
    sys.exit(main())
