#!/usr/bin/env python3
"""Call the running lab's fixed-candidate evaluation suite. Python standard library only."""
import argparse
import json
from pathlib import Path
import sys
import urllib.request

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--base-url', default='http://localhost:8080')
parser.add_argument('--output', default='reports/local-golden.json')
parser.add_argument('--timeout', type=int, default=2400, help='Client timeout for the whole offline suite')
parser.add_argument('--strict', action='store_true', help='Fail on any disagreement, error or skipped check')
args = parser.parse_args()
request = urllib.request.Request(args.base_url.rstrip('/') + '/api/golden', data=b'', method='POST')
try:
    with urllib.request.urlopen(request, timeout=args.timeout) as response:
        report = json.load(response)
except Exception as exc:
    print(f'Suite request failed ({type(exc).__name__}); check the server and mode.', file=sys.stderr)
    sys.exit(2)
path = Path(args.output)
path.parent.mkdir(parents=True, exist_ok=True)
path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
print(report['mode'])
print(report['interpretation'])
print(report['labelStatus'])
failed = False
for name, metric in report['metrics'].items():
    print(f"{name:16} agreement={metric['agreement']} defectRecall={metric['defectRecall']} "
          f"coverage={metric['coverage']:.3f} errors={metric['errors']} skipped={metric['skipped']}")
    failed |= (metric['falsePositive'] + metric['falseNegative'] + metric['errors'] + metric['skipped']) > 0
print(f'Full report: {path}')
sys.exit(1 if args.strict and failed else 0)
