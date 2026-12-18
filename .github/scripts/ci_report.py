"""Publish only test identifiers and outcomes. Raw JUnit XML can contain secrets."""
from collections import Counter, defaultdict
from html import escape
import json
import os
from pathlib import Path
import re
import sys
from xml.etree import ElementTree as ET


def module_name(suite):
    name = suite.replace("\\", "/")
    if name.startswith("com.ondemandmonitoring."):
        return name.split(".")[2]
    return re.sub(r"^.*?src/(features/)?", "", name).split("/")[0]


def read_reports(paths):
    cases, issues = [], []
    for path in paths:
        try:
            if b"<!DOCTYPE" in path.read_bytes():
                raise ValueError("unsupported XML")
            root = ET.parse(path).getroot()
            if root.tag not in ("testsuites", "testsuite"):
                raise ValueError("not JUnit")
            before = len(cases)
            for suite in root.iter("testsuite"):
                if suite.find("testsuite") is not None:
                    continue
                name = suite.attrib["name"]
                rows = suite.findall("testcase")
                if not rows or int(suite.attrib["tests"]) != len(rows):
                    issues.append(f"Empty or incomplete suite: {name}")
                counts = Counter()
                for row in rows:
                    state = next((kind for kind in ("error", "failure", "skipped")
                                  if row.find(kind) is not None), "passed")
                    counts[state] += 1
                    cases.append(dict(module=module_name(name), suite=name,
                                      test=row.attrib["name"], outcome=state))
                for kind, attr in (("failure", "failures"), ("error", "errors"), ("skipped", "skipped")):
                    if attr in suite.attrib and int(suite.get(attr)) != counts[kind]:
                        issues.append(f"Inconsistent {attr} count: {name}")
            if len(cases) == before or int(root.get("tests", len(cases) - before)) != len(cases) - before:
                issues.append(f"Empty or incomplete report: {path.name}")
        except (OSError, ET.ParseError, ValueError, KeyError):
            issues.append(f"Invalid JUnit report: {path.name}")
    if not cases:
        issues.append("No test results found")
    return cases, issues


def cell(value):
    return "<code>" + escape(" ".join(value.split())[:240]).replace("|", "&#124;") + "</code>"


def generate(label, paths, outcome, required=()):
    cases, issues = read_reports(paths)
    missing = set(required) - {case["suite"] for case in cases}
    issues.extend("Missing suite: " + name for name in sorted(missing))
    if outcome != "success":
        issues.append("Verification step did not succeed: " + outcome)
    groups = defaultdict(Counter)
    for case in cases:
        groups[case["module"]][case["outcome"]] += 1
    totals = Counter(case["outcome"] for case in cases)
    problems = [case for case in cases if case["outcome"] != "passed"]
    ok = not issues and not problems
    status = "PASS" if ok else "FAIL"
    sha = os.getenv("GITHUB_SHA", "local")
    lines = [f"## {label} test report · {status}", "",
             f"Commit `{sha[:12]}` · Build and test step **{outcome}** · {len(cases):,} tests · {totals['passed'] / max(1, len(cases)):.2%} passed", "",
             "| Module | Total | Passed | Failed | Errors | Skipped |",
             "|:--|--:|--:|--:|--:|--:|"]

    def row(title, c):
        return f"| {title} | {sum(c.values())} | {c['passed']} | {c['failure']} | {c['error']} | {c['skipped']} |"

    lines.append(row("**All**", totals))
    for name in sorted(groups):
        lines.append(row(cell(name), groups[name]))
    if not ok:
        lines += ["", "### Verification blocked", ""]
        lines.extend("- " + cell(issue) for issue in issues[:20])
        for case in problems[:40]:
            lines.append(f"- **{case['outcome']}** " + cell(case["suite"]) + " " + cell(case["test"]))
    lines += ["", "Full test list in the workflow artifact. Retention: 7 days.", ""]
    return ok, "\n".join(lines), dict(commit=sha, status=status, total=len(cases),
                                        counts=totals, issues=issues, cases=cases)


def main():
    label, folder, pattern, outcome, *required = sys.argv[1:]
    ok, summary, data = generate(label, sorted(Path(folder).glob(pattern)), outcome, required)
    dest = Path(os.environ["RUNNER_TEMP"]) / "odms-report"
    dest.mkdir(parents=True, exist_ok=True)
    (dest / "summary.md").write_text(summary, encoding="utf-8")
    (dest / "tests.json").write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
        stream.write(summary)
    if data["counts"].get("skipped"):
        print(f"::warning::{data['counts']['skipped']} unexpected skipped tests. See the job summary.")
    if not ok:
        print("::error::Test verification blocked. See the job summary and report artifact.")
        sys.exit(1)


if __name__ == "__main__":
    main()
