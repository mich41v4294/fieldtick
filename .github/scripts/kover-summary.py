#!/usr/bin/env python3
"""Prints a Markdown coverage table (overall and per package group) from a Kover XML report (JaCoCo format)."""
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict

try:
    root = ET.parse(sys.argv[1]).getroot()
except (OSError, ET.ParseError, IndexError):
    print("## Coverage (informational)\n\nNo Kover report was produced.")
    sys.exit(0)


def counters(node):
    return {c.get("type"): (int(c.get("missed")), int(c.get("covered"))) for c in node.findall("counter")}


def pct(pair):
    total = sum(pair)
    return "n/a" if total == 0 else f"{100 * pair[1] / total:.1f}%"


# Group packages by their first three segments (app.fieldtick.<area>), the closest thing the report has to a module.
groups = defaultdict(lambda: {"LINE": [0, 0], "BRANCH": [0, 0]})
for pkg in root.findall("package"):
    key = ".".join(pkg.get("name").split("/")[:3])
    for t, (m, c) in counters(pkg).items():
        if t in groups[key]:
            groups[key][t][0] += m
            groups[key][t][1] += c
total = counters(root)
print("## Coverage (informational)\n")
print(f"Overall: lines {pct(total.get('LINE', (0, 0)))}, branches {pct(total.get('BRANCH', (0, 0)))}\n")
print("| Package group | Lines | Branches |\n|---|---|---|")
for key in sorted(groups, key=lambda k: sum(groups[k]["LINE"]) and groups[k]["LINE"][1] / sum(groups[k]["LINE"])):
    print(f"| {key} | {pct(groups[key]['LINE'])} | {pct(groups[key]['BRANCH'])} |")
