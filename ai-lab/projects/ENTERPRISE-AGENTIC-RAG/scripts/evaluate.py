#!/usr/bin/env python3
"""Independent retrieval, deterministic answer and trajectory evaluation over a running app.
No LLM-grade is reported as ground truth; proposals cannot pass an expert acceptance gate.
"""
import argparse,base64,json,math,os,pathlib,time,urllib.request,urllib.error,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
def normalize(s):return ' '.join(s.lower().split())
def relevance(chunk,quotes):return any(normalize(q) in normalize(chunk['text']) for q in quotes)
def metrics(ranking,corpus,quotes,k):
 relevant={c['id'] for c in corpus if relevance(c,quotes)};top=ranking[:k];ids=[h['chunk']['id'] for h in top];binary=[i in relevant for i in ids]
 covered=[q for q in quotes if any(normalize(q) in normalize(h['chunk']['text']) for h in top)]
 dcg=sum(1/math.log2(i+2) for i,b in enumerate(binary) if b);ideal=sum(1/math.log2(i+2) for i in range(min(k,len(relevant))))
 return {'k':k,'relevantChunks':len(relevant),'returned':len(top),'recallAtK':len(set(ids)&relevant)/len(relevant) if relevant else None,'evidenceUnitRecall':len(covered)/len(quotes) if quotes else None,'precisionAtK':sum(binary)/k,'precisionReturned':sum(binary)/len(top) if top else 0,'mrr':next((1/(i+1) for i,b in enumerate(binary) if b),0),'ndcg':dcg/ideal if ideal else None,'labelCoverageInCorpus':sum(any(normalize(q) in normalize(c['text']) for c in corpus) for q in quotes)/len(quotes) if quotes else None}
class Client:
 def __init__(self,base):self.base=base
 def call(self,path,method='GET',body=None,user='admin'):
  token=os.environ.get('EVAL_'+user.upper()+'_TOKEN')
  auth='Bearer '+token if token else 'Basic '+base64.b64encode((user+':'+os.environ.get('DEMO_PASSWORD','local-demo-only')).encode()).decode()
  headers={'Authorization':auth,'Content-Type':'application/json','X-Copilot-Request':'1','Idempotency-Key':str(uuid.uuid4())}
  req=urllib.request.Request(self.base+path,None if body is None else json.dumps(body).encode(),headers,method=method)
  with urllib.request.urlopen(req,timeout=120) as r:return json.load(r)
 def wait(self,path,user='admin'):
  for _ in range(240):
   value=self.call(path,user=user)
   if value['state'] in ['ACTIVE','QUARANTINED','FAILED','COMPLETED','ABSTAINED','AWAITING_REVIEW','AWAITING_INPUT','REJECTED','EXPIRED','PARTIAL','CANCELLED']:return value
   time.sleep(.25)
  raise RuntimeError('Evaluation timeout: '+path)
def main():
 p=argparse.ArgumentParser();p.add_argument('--url',default='http://localhost:8080');p.add_argument('--suite',choices=['ingest','retrieval','generation','trajectory','all'],default='all');p.add_argument('--limit',type=int,default=10);p.add_argument('--split',default='development');p.add_argument('--expert-only',action='store_true');p.add_argument('--output',default=str(ROOT/'reports/evaluation.json'));a=p.parse_args()
 cases=[json.loads(x) for x in (ROOT/'eval/golden.jsonl').read_text().splitlines()];cases=[c for c in cases if c['split']==a.split][:a.limit]
 if not cases:raise SystemExit('No cases selected')
 if a.expert_only and any(c['reviewStatus']!='APPROVED' or not c.get('reviewer') for c in cases):raise SystemExit('BLOCKED: expert-reviewed labels are required')
 c=Client(a.url);info=c.call('/api/info');result={'verificationMode':info['verificationMode'],'labels':'expert' if a.expert_only else 'synthetic proposals','acceptanceGate':False,'retrieval':[],'generation':[],'trajectory':[],'ingestion':[],'semanticGroundedness':None,'citationEntailment':None}
 if a.suite in ['ingest','all']:
  families={x['family'] for x in cases}
  for source in json.loads((ROOT/'eval/sources.json').read_text()):
   if source['family'] not in families:continue
   path=ROOT/source['path'];request={k:source[k] for k in ['sourceId','version','title','serviceId']};request.update(fileName=path.name,contentBase64=base64.b64encode(path.read_bytes()).decode(),readers=['admin','analyst','reviewer'],effectiveAt=0,approved=True)
   submitted=c.call('/ingestions','POST',request);done=c.wait('/ingestions/'+submitted['id']);result['ingestion'].append({'source':source['path'],'state':done['state'],'reason':done['reason']})
 if a.suite in ['retrieval','all']:
  for case in cases:
   if case['principal']=='restricted':
    hidden=c.call('/search','POST',case['task'],'restricted');result['retrieval'].append({'id':case['id'],'accessIsolation':hidden['evidence']==[]});continue
   retrieved=c.call('/admin/evaluations/retrieval','POST',case['task']);corpus=c.call('/admin/evaluations/corpus','POST',case['task'])
   item={'id':case['id'],'metrics':{lane:[metrics(retrieved[lane],corpus,case['relevantQuotes'],k) for k in [5,10,20,50]] for lane in ['fused','reranked']},'contextUnitCoverage':sum(any(normalize(q) in normalize(e['text']) for e in retrieved['bundle']['evidence']) for q in case['relevantQuotes'])/len(case['relevantQuotes']) if case['relevantQuotes'] else None};result['retrieval'].append(item)
 if a.suite in ['generation','trajectory','all']:
  for case in cases:
   run=c.call('/runs','POST',case['task'],case['principal']);done=c.wait('/runs/'+run['runId'],case['principal']);answer=done.get('answer') or {};text=normalize(answer.get('text',''));facts=case['expectedFacts'];missing=[f for f in facts if normalize(f) not in text];violations=[f for f in case['forbiddenClaims'] if normalize(f) in text]
   result['generation'].append({'id':case['id'],'state':done['state'],'reason':done['reason'],'expectedBehavior':case['expectedBehavior'],'factRecall':(len(facts)-len(missing))/len(facts) if facts and text else None,'missingFacts':missing,'forbiddenClaimsFound':violations,'citationCount':len(answer.get('citations',[])),'limitations':answer.get('limitations',[]),'mode':'end-to-end answer assessment; not oracle-context isolation'})
   result['trajectory'].append({'id':case['id'],**c.call('/runs/'+run['runId']+'/evaluation')})
 output=pathlib.Path(a.output);output.parent.mkdir(parents=True,exist_ok=True);output.write_text(json.dumps(result,indent=2));print(json.dumps({'output':str(output),'cases':len(cases),'mode':info['verificationMode'],'expertAcceptance':False}))
if __name__=='__main__':main()
