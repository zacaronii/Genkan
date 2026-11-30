#!/usr/bin/env python3
"""Prints each failed unit test from JUnit XML reports: its class and name, its message, and the
lines of its trace that tell where (Genkan's own frames, every "Caused by" and "Suppressed", each
with the frame under it). An uncaught coroutine exception's real cause is a Suppressed one.

Usage: failed-tests.py DIR [SUMMARY_FILE]  (SUMMARY_FILE: GitHub's step summary, Markdown)
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET

MAX_TRACE_LINES = 14


def telling(trace):
    """The trace's telling lines: the first, Caused by/Suppressed with the frame under each, Genkan's frames."""
    lines = [l.rstrip() for l in trace.splitlines() if l.strip()]
    out = []
    for i, line in enumerate(lines):
        s = line.strip()
        keep = i == 0 or s.startswith(("Caused by", "Suppressed:")) or "app.genkan." in s or "com.swordfish." in s
        if not keep and i > 0 and lines[i - 1].strip().startswith(("Caused by", "Suppressed:")):
            keep = True
        if keep and (not out or out[-1] != line):
            out.append(line)
    return out[:MAX_TRACE_LINES] + (["\t..."] if len(out) > MAX_TRACE_LINES else [])


def failures(directory):
    for path in sorted(glob.glob(os.path.join(directory, "*.xml"))):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for case in root.iter("testcase"):
            for problem in list(case.findall("failure")) + list(case.findall("error")):
                message = (problem.get("message") or "").strip().splitlines()
                yield case.get("classname", "?"), case.get("name", "?"), message[0] if message else "", telling(problem.text or "")


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    found = list(failures(sys.argv[1]))
    if not found:
        print("No failed tests in the reports.")
        return 0
    print(f"{len(found)} failed test(s):")
    for cls, name, message, trace in found:
        print(f"\n::error title=Failed test::{cls} > {name}: {message}")
        print("\n".join(trace))
    if len(sys.argv) > 2:
        with open(sys.argv[2], "a") as summary:
            summary.write(f"### {len(found)} failed test(s)\n")
            for cls, name, message, trace in found:
                summary.write(f"\n**{cls}** › `{name}`\n\n```\n" + "\n".join(trace) + "\n```\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
