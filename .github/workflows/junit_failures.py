#!/usr/bin/env python3
"""Turn Gradle JUnit XML results into a Markdown failure report.

Usage: junit_failures.py TITLE [ROOT]
  TITLE  heading for the report
  ROOT   directory to scan for **/build/test-results/<task>/*.xml (default: .)

Appends Markdown to $GITHUB_STEP_SUMMARY when set (stdout otherwise) and,
inside GitHub Actions, prints one ::error annotation per failing test to stdout
(GitHub shows the first 10 per step on the run page). Exit code is always 0; failing the
build is left to Gradle.
"""
import glob
import html
import os
import sys
import xml.etree.ElementTree as ET

MAX_TRACE_LINES = 40
MAX_FAILURES = 50
MAX_ANNOTATIONS = 10
MAX_BODY = 900_000          # step summary limit is 1 MiB


def fence(text):
    longest = run = 0
    for ch in text:
        run = run + 1 if ch == '`' else 0
        longest = max(longest, run)
    return '`' * max(3, longest + 1)


def trim(trace):
    lines = trace.strip().splitlines()
    if len(lines) > MAX_TRACE_LINES:
        lines = lines[:MAX_TRACE_LINES] + [f'\t... {len(lines) - MAX_TRACE_LINES} more lines']
    return '\n'.join(lines)


def escape_annotation(s):
    return s.replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')


def collect(root):
    """-> {task: [tests, skipped, [(name, message, trace, seconds)]]}"""
    groups = {}
    seen = set()
    for f in sorted(glob.glob(os.path.join(root, '**/build/test-results/**/*.xml'), recursive=True)):
        real = os.path.realpath(f)
        if real in seen:
            continue
        seen.add(real)
        # .../build/test-results/<task>/TEST-x.xml -> task name ("test", "testNG", ...)
        parts = f.split(os.sep)
        task = parts[parts.index('test-results') + 1] if 'test-results' in parts else '?'
        try:
            doc = ET.parse(f).getroot()
        except ET.ParseError:
            continue
        g = groups.setdefault(task, [0, 0, []])
        suites = [doc] if doc.tag == 'testsuite' else doc.iter('testsuite')
        for s in suites:
            for tc in s.iter('testcase'):
                g[0] += 1
                if tc.find('skipped') is not None:
                    g[1] += 1
                for kind in ('failure', 'error'):
                    for e in tc.findall(kind):
                        name = f"{tc.get('classname', '?')}.{tc.get('name', '?')}"
                        g[2].append((name, e.get('message') or '', e.text or e.get('type') or '',
                                     tc.get('time', '')))
    return groups


def main():
    title = sys.argv[1] if len(sys.argv) > 1 else 'Test results'
    root = sys.argv[2] if len(sys.argv) > 2 else '.'
    groups = collect(root)
    in_actions = os.environ.get('GITHUB_ACTIONS') == 'true'

    total = sum(g[0] for g in groups.values())
    failed = sum(len(g[2]) for g in groups.values())
    skipped = sum(g[1] for g in groups.values())

    icon = '❌' if failed else ('⚠️' if not groups else '✅')
    out = [f'## {icon} {html.escape(title)}', '']
    if not groups:
        out.append('No test result files found (did compilation fail?).')
    else:
        out += ['| Task | Tests | Passed | Failed | Skipped |', '|---|--:|--:|--:|--:|']
        for task, (n, sk, fl) in sorted(groups.items()):
            out.append(f'| `{task}` | {n} | {n - sk - len(fl)} | {len(fl)} | {sk} |')
        out.append(f'| **total** | **{total}** | **{total - skipped - failed}** | **{failed}** | **{skipped}** |')

    annotations = 0
    for task, (_, _, fl) in sorted(groups.items()):
        if not fl:
            continue
        out += ['', f'### Failures in `{task}`', '']
        for name, msg, trace, secs in fl[:MAX_FAILURES]:
            t = trim(trace)
            fe = fence(t)
            first = msg.strip().splitlines()[0][:200] if msg.strip() else ''
            took = f' ({secs}s)' if secs else ''
            out += ['<details>',
                    f'<summary><code>{html.escape(name)}</code>{took}'
                    f'{" — " + html.escape(first) if first else ""}</summary>',
                    '', fe + 'text', t, fe, '', '</details>']
            if in_actions and annotations < MAX_ANNOTATIONS:
                annotations += 1
                print(f'::error title={escape_annotation(name)}::{escape_annotation(first or "failed")}')
        if len(fl) > MAX_FAILURES:
            out.append(f'\n…and {len(fl) - MAX_FAILURES} more failures in `{task}`.')

    body = '\n'.join(out) + '\n'
    if len(body) > MAX_BODY:
        body = body[:MAX_BODY] + '\n\n…(truncated)\n'
    summary = os.environ.get('GITHUB_STEP_SUMMARY')
    if summary:
        with open(summary, 'a', encoding='utf-8') as f:
            f.write(body)
    else:
        sys.stdout.write(body)


if __name__ == '__main__':
    main()
