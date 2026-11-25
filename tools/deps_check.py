#!/usr/bin/env python3
"""Reads the pin file and the OSV answers for tools/deps_check.sh (audit X3-08). Standard library only; no network (curl does that)."""
import argparse
import datetime
import json
import re
import sys
from pathlib import Path


def die(message, code=2):
    sys.stderr.write(message + "\n")
    sys.exit(code)


def read_pins(path):
    """[(jar name, group, artifact, version)] from the third column of the pin file."""
    rows = []
    for number, line in enumerate(Path(path).read_text(encoding="utf-8").splitlines(), 1):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        columns = line.split()
        if len(columns) != 3 or columns[2].count(":") != 2:
            die("CAT-DEPS-1: %s line %d: expected '<sha256>  <jar>  <group:artifact:version>'" % (path, number))
        group, artifact, version = columns[2].split(":")
        rows.append((columns[1], group, artifact, version))
    if not rows:
        die("CAT-DEPS-1: %s pins no jar" % path)
    return rows


def read_known(path):
    """{(advisory id, coordinates): (reason, date)}; a malformed line stops the run (an acceptance without a reason or a date is none)."""
    known = {}
    if not Path(path).exists():
        return known
    for number, line in enumerate(Path(path).read_text(encoding="utf-8").splitlines(), 1):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = [p.strip() for p in line.split("|")]
        head = parts[0].split()
        ok = len(parts) == 3 and len(head) == 2 and head[1].count(":") == 2 and parts[1] and re.fullmatch(r"\d{4}-\d{2}-\d{2}", parts[2])
        if ok:
            try:
                datetime.date.fromisoformat(parts[2])
            except ValueError:
                ok = False
        if not ok:
            die("CAT-DEPS-3: %s line %d: expected '<advisory id> <group:artifact:version> | <why> | <YYYY-MM-DD>'" % (path, number))
        known[(head[0], head[1])] = (parts[1], parts[2])
    return known


def fixed_versions(details, package):
    out = []
    for affected in details.get("affected", []):
        if affected.get("package", {}).get("name") != package:
            continue
        for rng in affected.get("ranges", []):
            for event in rng.get("events", []):
                if "fixed" in event and event["fixed"] not in out:
                    out.append(event["fixed"])
    return out


def cmd_query(args):
    queries = [{"package": {"name": "%s:%s" % (g, a), "ecosystem": "Maven"}, "version": v} for _, g, a, v in read_pins(args.pins)]
    print(json.dumps({"queries": queries}))


def load_answer(path, expected):
    try:
        answer = json.loads(Path(path).read_text(encoding="utf-8"))
        results = answer["results"]
    except (ValueError, KeyError, OSError) as ex:
        sys.stderr.write("CAT-DEPS-4: the OSV answer cannot be read (%s): the advisories were not checked.\n" % ex)
        sys.exit(3)
    if len(results) != expected:
        sys.stderr.write("CAT-DEPS-4: OSV answered %d result(s) for %d jar(s): the advisories were not checked.\n" % (len(results), expected))
        sys.exit(3)
    for result in results:
        if "next_page_token" in result:
            sys.stderr.write("CAT-DEPS-4: OSV paged an answer (next_page_token), which this script does not follow: the advisories were not all read.\n")
            sys.exit(3)
    return results


def cmd_ids(args):
    ids = []
    for result in json.loads(Path(args.answer).read_text(encoding="utf-8")).get("results", []):
        for vuln in result.get("vulns", []):
            if vuln["id"] not in ids:
                ids.append(vuln["id"])
    print("\n".join(ids))


def cmd_evaluate(args):
    pins = read_pins(args.pins)
    known = read_known(args.known)
    results = load_answer(args.answer, len(pins))
    lines = []
    open_count = 0
    accepted_count = 0
    seen = set()
    advisories = 0
    for (jar, group, artifact, version), result in zip(pins, results):
        coordinates = "%s:%s:%s" % (group, artifact, version)
        vulns = result.get("vulns", [])
        lines.append("%s (%s): %d advisory id(s)" % (jar, coordinates, len(vulns)))
        for vuln in vulns:
            advisories += 1
            vid = vuln["id"]
            seen.add((vid, coordinates))
            detail_file = Path(args.details) / (vid + ".json")
            details = json.loads(detail_file.read_text(encoding="utf-8")) if detail_file.exists() else {}
            cve = next((a for a in details.get("aliases", []) if a.startswith("CVE-")), "")
            severity = details.get("database_specific", {}).get("severity", "?")
            summary = (details.get("summary") or "(no detail read)")[:90]
            fixed = ", ".join(fixed_versions(details, "%s:%s" % (group, artifact))) or "?"
            text = "%s %s [%s] %s | %s | fixed: %s" % (vid, cve, severity, artifact, summary, fixed)
            if (vid, coordinates) in known:
                accepted_count += 1
                lines.append("  ACCEPTED %s | %s (%s)" % (text, known[(vid, coordinates)][0], known[(vid, coordinates)][1]))
            else:
                open_count += 1
                lines.append("  ADVISORY %s" % text)
    for (vid, coordinates) in sorted(set(known) - seen):
        lines.append("STALE   %s %s is in tools/DEPS-KNOWN.txt but OSV no longer reports it for that jar: remove the line" % (vid, coordinates))
    lines.append("")
    lines.append("OSV: %d jar(s) checked, %d advisory id(s), %d accepted in tools/DEPS-KNOWN.txt, %d not accepted" % (len(pins), advisories, accepted_count, open_count))
    verdict = ("FAIL: %d advisory(ies) neither fixed nor accepted (with a reason and a date) in tools/DEPS-KNOWN.txt" % open_count) if open_count else "OK: no advisory that is not accepted"
    lines.append(verdict)
    text = "\n".join(lines)
    print(text)
    if args.report_file:
        Path(args.report_file).write_text("Advisory check of the embedded jars against OSV on %s (tools/deps_check.sh)\n%s\n" % (datetime.date.today().isoformat(), text), encoding="utf-8")
    sys.exit(1 if open_count else 0)


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    q = sub.add_parser("query")
    q.add_argument("--pins", required=True)
    q.set_defaults(run=cmd_query)
    i = sub.add_parser("ids")
    i.add_argument("--answer", required=True)
    i.set_defaults(run=cmd_ids)
    e = sub.add_parser("evaluate")
    e.add_argument("--pins", required=True)
    e.add_argument("--known", required=True)
    e.add_argument("--answer", required=True)
    e.add_argument("--details", required=True)
    e.add_argument("--report-file", default="")
    e.set_defaults(run=cmd_evaluate)
    args = parser.parse_args()
    args.run(args)


if __name__ == "__main__":
    main()
