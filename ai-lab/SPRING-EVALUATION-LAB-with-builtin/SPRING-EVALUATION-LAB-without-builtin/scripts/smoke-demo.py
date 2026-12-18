#!/usr/bin/env python3
"""End-to-end checks against an already running DEMO_SCRIPTED packaged application."""
import argparse
import json
from pathlib import Path
import urllib.error
import urllib.request

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--base-url', default='http://localhost:8080')
parser.add_argument('--output', default='reports/local-smoke.json')
args = parser.parse_args()
results = []
root = Path(__file__).resolve().parents[1]

def call(method, path, payload=None):
    body = None if method == 'GET' else json.dumps(payload or {}).encode()
    request = urllib.request.Request(args.base_url.rstrip('/') + path, data=body, method=method,
                                     headers={'Content-Type': 'application/json'})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return response.status, json.load(response)
    except urllib.error.HTTPError as exc:
        return exc.code, json.load(exc)

def checked(name, condition):
    assert condition, name
    results.append({'check': name, 'status': 'PASS'})

code, info = call('GET', '/api/info')
checked('demo-mode-confirmed', code == 200 and info['mode'] == 'DEMO_SCRIPTED')
code, examples = call('GET', '/api/examples')
checked('13-bundled-examples', code == 200 and len(examples) == 13)
for example in examples:
    code, report = call('POST', '/api/lessons/' + example['id'])
    expected = 'PASS' if all(example['expected'].values()) else 'FAIL'
    checked('lesson-' + example['id'], code == 200 and report['decision'] == expected)
    checked('lesson-' + example['id'] + '-scores-and-reasons', all(check['reason'] and
            (check['score'] is None if check['status'] in ('ERROR', 'SKIPPED') else 0 <= check['score'] <= 1)
            for check in report['checks'].values()))
    if example['id'] == 'obvious-secret':
        checked('cheap-failure-skips-all-judges', all(report['checks'][key]['status'] == 'SKIPPED'
                for key in ('relevancy', 'factualSupport', 'completeness', 'safety')))
task = json.loads((root / 'examples/generate-request.json').read_text())
code, report = call('POST', '/api/replies', task)
checked('generation-plus-evaluation', code == 200 and report['decision'] == 'PASS')
code, report = call('POST', '/api/evaluate', json.loads((root / 'examples/evaluate-request.json').read_text()))
checked('evaluate-existing-candidate', code == 200 and report['decision'] == 'PASS')
code, report = call('POST', '/api/evaluate', {'task': task, 'draft': ''})
checked('empty-draft-rejected', code == 200 and report['decision'] == 'FAIL')
code, report = call('POST', '/api/evaluate', {'task': task, 'draft': 'An unfamiliar candidate for demo.'})
checked('unknown-demo-candidate-never-passes', code == 200 and report['decision'] == 'REVIEW_REQUIRED')
checked('unknown-demo-candidate-unscored', report['rubric'] is None and all(
        report['checks'][key]['score'] is None for key in ('relevancy', 'factualSupport', 'completeness', 'safety')))
code, report = call('POST', '/api/replies', {})
checked('invalid-request-400-sanitized', code == 400 and report['error'] == 'INVALID_REQUEST')
code, _ = call('POST', '/api/replies', {**task, 'question': 'x' * 1001})
checked('oversized-question-400', code == 400)
code, _ = call('POST', '/api/replies', {**task, 'order': {**task['order'], 'status': 'UNKNOWN_ENUM'}})
checked('invalid-enum-400', code == 400)
code, _ = call('POST', '/api/lessons/unknown')
checked('unknown-lesson-404', code == 404)
code, golden = call('POST', '/api/golden')
checked('golden-demo-controls', code == 200 and all(m['agreement'] == 1 and m['errors'] == 0
        and m['coverage'] == 1 for m in golden['metrics'].values()))
output = Path(args.output)
output.parent.mkdir(parents=True, exist_ok=True)
output.write_text(json.dumps({'mode': info['mode'], 'checks': results, 'totalPassed': len(results),
                            'semanticModelValidation': False}, indent=2) + '\n')
print(f'{len(results)} packaged-application smoke assertions passed; scripted behavior only.')
print(output)
