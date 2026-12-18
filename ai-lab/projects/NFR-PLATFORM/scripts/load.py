#!/usr/bin/env python3
"""Local read-only investigation admission benchmark. Reports observations, not an SLO certification."""
import argparse,concurrent.futures,json,time,urllib.request,urllib.error,uuid,statistics
from pathlib import Path
parser=argparse.ArgumentParser();parser.add_argument('--requests',type=int,default=20);parser.add_argument('--concurrency',type=int,default=4);args=parser.parse_args()
env=dict(line.split('=',1) for line in Path('.env').read_text().splitlines() if '=' in line and not line.startswith('#'))
def call(_):
    request=urllib.request.Request('http://127.0.0.1:8081/api/payments/P124/investigations',data=json.dumps({'question':'Explain pending settlement P124'}).encode(),headers={'Authorization':'Bearer '+env['NFR_ANALYST_TOKEN'],'Content-Type':'application/json','Idempotency-Key':str(uuid.uuid4())})
    start=time.perf_counter()
    try:
        with urllib.request.urlopen(request,timeout=10) as r:status=r.status;r.read()
    except urllib.error.HTTPError as e:status=e.code
    except Exception:status=0
    return status,(time.perf_counter()-start)*1000
with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as pool:results=list(pool.map(call,range(args.requests)))
latencies=sorted(r[1] for r in results)
def percentile(p):return latencies[min(len(latencies)-1,int((len(latencies)-1)*p))]
report={'kind':'admission-only','requests':args.requests,'concurrency':args.concurrency,'statusCounts':{str(s):sum(r[0]==s for r in results) for s,_ in results},'p50Ms':percentile(.5),'p95Ms':percentile(.95),'p99Ms':percentile(.99),'note':'Fixture/local results; excludes workflow completion and reviewer wait.'}
Path('verification').mkdir(exist_ok=True);Path('verification/local-load.json').write_text(json.dumps(report,indent=2));print(json.dumps(report,indent=2))
