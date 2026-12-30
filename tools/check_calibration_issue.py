#!/usr/bin/env python3
"""Check the calibration entry inside an issue body, for the triage workflow.

Reads the issue body from the ISSUE_BODY environment variable — never from the command line, since
it is text a stranger wrote — pulls out the first fenced JSON block, and runs it through the same
checks a merge would (tools/apply_calibration.py --dry-run). Prints a Markdown comment on stdout and
one label on the last line of stderr: new, confirms, duplicate, disagrees or invalid.
"""
import json
import os
import re
import subprocess
import sys
import tempfile

CALIBRATIONS = 'data/curated/calibrations.json'


def verdict(label, text):
    print(text)
    print(label, file=sys.stderr)
    sys.exit(0)


def main():
    body = os.environ.get('ISSUE_BODY', '')
    block = re.search(r'```json\s*(\{.*?\})\s*```', body, re.S)
    if not block:
        verdict('invalid', 'No JSON entry found in this issue. The app writes one under *Open an issue*; '
                           'pasting it into the **calibrations.json entry** field is enough.')

    try:
        entry = json.loads(block.group(1))
    except json.JSONDecodeError as e:
        verdict('invalid', f'The entry is not valid JSON: `{e}`.')

    on_file = {}
    for existing in json.load(open(CALIBRATIONS)).get('calibrations', []):
        for model in existing.get('models', []):
            for maximum in existing.get('maxima', []):
                on_file[(model.lower(), tuple(maximum['addr']))] = maximum['max']

    with tempfile.NamedTemporaryFile('w', suffix='.json', delete=False) as handle:
        json.dump(entry, handle)

    here = os.path.dirname(os.path.abspath(__file__))
    run = subprocess.run(
        [sys.executable, os.path.join(here, 'apply_calibration.py'), handle.name, '--dry-run'],
        capture_output=True, text=True,
    )
    os.unlink(handle.name)

    models = [m for m in entry.get('models', []) if isinstance(m, str)]
    rows = []
    for maximum in entry.get('maxima', []) if isinstance(entry.get('maxima'), list) else []:
        addr, value = maximum.get('addr'), maximum.get('max')
        if not isinstance(addr, list):
            continue
        for model in models:
            known = on_file.get((model.lower(), tuple(addr)))
            state = 'new' if known is None else 'confirms' if known == value else f'**disagrees** with {known}'
            rows.append(f'| `{model}` | {addr} | {value} | {state} |')
    table = '\n'.join(['| model | addr | max | against what is on file |', '|---|---|---|---|'] + rows)

    if run.returncode != 0:
        reason = run.stderr.strip().removeprefix('refused: ')
        label = 'disagrees' if 'already calibrated' in reason else 'invalid'
        verdict(label, f'Checked automatically — **not mergeable as it stands.**\n\n> {reason}\n\n{table}')

    if 'already on file' in run.stdout:
        verdict('duplicate', 'Checked automatically — **every maximum here is already on file** with the same '
                             f'value, so there is nothing to merge. A second unit agreeing is still evidence; '
                             f'a second submission from the same printer is not.\n\n{table}')

    label = 'confirms' if rows and all('confirms' in row for row in rows) else 'new'
    verdict(label, f'Checked automatically — the entry is well-formed and consistent with the layouts.\n\n{table}\n\n'
                   'A maintainer still decides what to merge: when several counters are claimed at service '
                   'required, only one of them stopped the printer.')


if __name__ == '__main__':
    main()
