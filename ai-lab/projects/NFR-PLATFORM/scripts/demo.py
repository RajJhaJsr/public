#!/usr/bin/env python3
"""Exercise the local fixture stack, including a separately authenticated reviewer."""
import json,time,urllib.request,urllib.error
from pathlib import Path

env=dict(line.split('=',1) for line in Path('.env').read_text().splitlines() if '=' in line and not line.startswith('#'))
def request(port,path,token,body=None,key=None):
    headers={'Authorization':'Bearer '+token,'Content-Type':'application/json'}
    if key:headers['Idempotency-Key']=key
    req=urllib.request.Request(f'http://127.0.0.1:{port}'+path,data=None if body is None else json.dumps(body).encode(),headers=headers)
    try:
        with urllib.request.urlopen(req,timeout=15) as response:
            data=response.read();return json.loads(data) if data else {}
    except urllib.error.HTTPError as e:
        raise RuntimeError(f'{path}: HTTP {e.code}: {e.read().decode()}') from None
def wait(port,run,token):
    for _ in range(300):
        result=request(port,'/api/runs/'+run,token)
        if result['status'] not in ['QUEUED','RUNNING','EXECUTING']:return result
        time.sleep(.2)
    raise TimeoutError('Inspect the outbox, Temporal UI and application logs for run '+run)

analyst=env['NFR_ANALYST_TOKEN'];reviewer=env['NFR_REVIEWER_TOKEN']
payment=request(8081,'/api/payments/P123/investigations',analyst,{'question':'Investigate duplicate payment P123'},'demo-payment-0001')['runId']
state=wait(8081,payment,analyst)
if state['status']=='WAITING_FOR_APPROVAL':
    proposal=json.loads(state['proposal'])
    request(8081,'/api/runs/'+payment+'/approval',reviewer,{'proposalHash':proposal['hash'],'decision':'ACCEPT','reason':'Local simulator evidence reviewed by the independent reviewer identity.'})
    for _ in range(300):
        state=wait(8081,payment,analyst)
        if state['status']!='WAITING_FOR_APPROVAL':break
        time.sleep(.2)
print('Payment:',payment,state['status'])
audit=request(8081,'/api/runs/'+payment+'/audit',reviewer)
print('Payment audit chain valid:',audit['chainValid'])
request(8081,'/api/runs/'+payment+'/feedback',reviewer,{'classification':'ACCEPT','reason':'Demo outcome reconciled','downstreamSuccess':state['status']=='COMPLETED'})
units=[{'id':'commercial','version':'v1','specialist':'commercial','text':'Liability is unlimited.'},{'id':'privacy','version':'v1','specialist':'privacy','text':'Personal data is retained for thirty days.'},{'id':'operations','version':'v1','specialist':'operations','text':'The service-level commitment is 99.9 percent uptime.'}]
review=request(8082,'/api/reviews',reviewer,{'supplierId':'SUP-1','units':units},'demo-contract-0001')['runId']
state=wait(8082,review,reviewer)
print('Contract:',review,state['status'])
if state['status']!='COMPLETED':print('Inspect result:',state.get('result'))
else:print('Completed section count:',len(json.loads(state['result'])['units']))
