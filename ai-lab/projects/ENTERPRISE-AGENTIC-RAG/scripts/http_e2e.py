#!/usr/bin/env python3
"""Real Spring Boot process + HTTP + Spring Batch + JDBC. Inference remains explicit fixtures."""
import base64,json,os,pathlib,socket,subprocess,tempfile,time,urllib.request,urllib.error,uuid,shutil,concurrent.futures,statistics
ROOT=pathlib.Path(__file__).resolve().parents[1]
JAVA=os.environ.get('JAVA_HOME','')+'/bin/java' if os.environ.get('JAVA_HOME') else 'java'
JAR=ROOT/'target/enterprise-agentic-rag-1.0.0.jar'
REPORT=ROOT/'reports/http-e2e.json'
def main():
 results=[]
 with tempfile.TemporaryDirectory(prefix='copilot-http-') as temporary:
  with socket.socket() as s:s.bind(('127.0.0.1',0));port=s.getsockname()[1]
  log=open(pathlib.Path(temporary)/'application.log','w+')
  def launch(database):return subprocess.Popen([JAVA,'-jar',str(JAR),'--spring.profiles.active=demo',f'--server.port={port}','--copilot.poll-ms=40',f'--spring.datasource.url=jdbc:h2:file:{database};DB_CLOSE_ON_EXIT=FALSE;WRITE_DELAY=0'],cwd=ROOT,stdout=log,stderr=subprocess.STDOUT)
  process=launch(temporary+'/db')
  base=f'http://127.0.0.1:{port}'
  def request(path,method='GET',body=None,user='analyst',expected=200,headers=None):
   h={'Authorization':'Basic '+base64.b64encode((user+':local-demo-only').encode()).decode(),'X-Copilot-Request':'1'}
   if body is not None:h['Content-Type']='application/json'
   h.update(headers or {})
   req=urllib.request.Request(base+path,None if body is None else json.dumps(body).encode(),h,method=method)
   try:
    with urllib.request.urlopen(req,timeout=30) as response:status=response.status;data=response.read()
   except urllib.error.HTTPError as e:status=e.code;data=e.read()
   assert status==expected,(path,status,data[:300])
   return json.loads(data) if data else {}
  def wait(path,user='analyst',states=('COMPLETED','ABSTAINED','FAILED','EXPIRED','AWAITING_REVIEW','REJECTED')):
   for _ in range(400):
    data=request(path,user=user)
    if data['state'] in states:return data
    time.sleep(.05)
   raise AssertionError(('deadline',path,data))
  def ready():
   for _ in range(300):
    try:
     request('/actuator/health');break
    except Exception:
     if process.poll() is not None:raise AssertionError('Application exited')
     time.sleep(.1)
   else:raise AssertionError('Application did not start')
  try:
   ready()
   info=request('/api/info');assert info['verificationMode']=='FIXTURE_NOT_LIVE_LLM'
   source='''# ACH Intake\n## Restart controls\nACH-INTAKE is operated by the Operations team.\n\nRestart requires Operations Lead approval.\n\nDo not restart during active settlement processing.\n\nInput consumption must be paused before restart.\n\nThe main risk is duplicate processing after restart.\n\nRollback conditions require a failed reconciliation check.\n\nVerify rollback test evidence before proposing a change.\n'''
   for version in ['v3','v4']:
    body={'sourceId':'runbook','version':version,'title':'ACH Intake Runbook','serviceId':'ACH-INTAKE','fileName':'runbook.md','contentBase64':base64.b64encode(source.replace('Operations Lead approval','one Operations Lead approval' if version=='v3' else 'Operations Lead approval').encode()).decode(),'readers':['admin','analyst','reviewer'],'effectiveAt':0,'approved':True}
    job=request('/ingestions','POST',body,'admin',202);done=wait('/ingestions/'+job['id'],'admin',('ACTIVE','QUARANTINED','FAILED'));assert done['state']=='ACTIVE',done
   results.append({'test':'HTTP ingestion through Spring Batch, v3/v4','passed':True})
   task={'type':'PROCEDURE_QA','question':'What approval, restrictions and prerequisites apply to ACH-INTAKE restart?','serviceId':'ACH-INTAKE','documentId':None,'versions':[]}
   hidden=request('/search','POST',task,'restricted');assert hidden['evidence']==[]
   results.append({'test':'Restricted user cannot retrieve titles or content','passed':True})
   headers={'Idempotency-Key':str(uuid.uuid4())}
   run=request('/runs','POST',task,expected=202,headers=headers);duplicate=request('/runs','POST',task,expected=202,headers=headers);assert run['runId']==duplicate['runId']
   answer=wait('/runs/'+run['runId']);assert answer['state']=='COMPLETED',answer;assert 'settlement' in answer['answer']['text']
   citation=request('/citations/'+answer['answer']['citations'][0]['id']);assert citation['textHash']==answer['answer']['citations'][0]['excerptHash']
   request('/runs/'+run['runId']+'/candidates',expected=403)
   results.append({'test':'Q&A, idempotency, protected drafts and citation resolution','passed':True})
   comparison=dict(task,type='VERSION_COMPARISON',question='Compare ACH-INTAKE v3 and v4',documentId='runbook',versions=['v3','v4'])
   run2=request('/runs','POST',comparison,expected=202,headers={'Idempotency-Key':str(uuid.uuid4())});done=wait('/runs/'+run2['runId']);assert done['state']=='COMPLETED',done
   assert {c['version'] for c in done['answer']['citations']}=={'v3','v4'}
   results.append({'test':'Two-version comparison through planner and evidence workflow','passed':True})
   brief=dict(task,type='OPERATIONAL_BRIEF',question='Draft ACH-INTAKE change readiness brief')
   run3=request('/runs','POST',brief,expected=202,headers={'Idempotency-Key':str(uuid.uuid4())});held=wait('/runs/'+run3['runId']);assert held['state']=='AWAITING_REVIEW',held;assert held['answer'] is None
   before_budget=held['budget'];process.kill();process.wait(timeout=15);process=launch(temporary+'/db');ready();recovered=request('/runs/'+run3['runId']);assert recovered['state']=='AWAITING_REVIEW',recovered;assert recovered['budget']==before_budget;assert recovered['reviewId']==held['reviewId']
   results.append({'test':'Hard-kill restart preserves review state and root budgets','passed':True})
   detail=request('/reviews/'+held['reviewId'],user='reviewer');review=detail['review'];assert detail['candidate']['draft']['claims']
   decision={'action':'APPROVE','expectedRevision':review['revision'],'binding':review['binding'],'reason':'Inspected every source and condition','editedDraft':None}
   request('/reviews/'+review['id']+'/decisions','POST',decision,'reviewer');done=wait('/runs/'+run3['runId']);assert done['state']=='COMPLETED',done
   results.append({'test':'Mandatory review, authorized distinct reviewer, release','passed':True})
   request('/runs','POST',task,expected=403,headers={'Idempotency-Key':'missing-boundary','X-Copilot-Request':'0'})
   results.append({'test':'Cross-site mutation boundary','passed':True})
   process.terminate();process.wait(timeout=45);shutil.copy2(temporary+'/db.mv.db',temporary+'/restored.mv.db');process=launch(temporary+'/restored');ready()
   restored=request('/runs/'+run3['runId']);assert restored['state']=='COMPLETED';assert restored['answer']['candidateHash']==done['answer']['candidateHash']
   results.append({'test':'Offline H2 backup/restore preserves released answer bindings','passed':True})
   def read_search(_):
    start=time.monotonic();value=request('/search','POST',task);assert value['evidence'];return (time.monotonic()-start)*1000
   with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:latencies=list(pool.map(read_search,range(20)))
   results.append({'test':'Bounded concurrent retrieval workload, 20 requests / 4 clients','passed':True,'p50Ms':round(statistics.median(latencies),2),'p95Ms':round(sorted(latencies)[18],2),'model':'fixture only, not a production SLO'})
   evaluation=subprocess.run([os.environ.get('PYTHON','python3'),str(ROOT/'scripts/evaluate.py'),'--url',base,'--suite','all','--limit','10','--output',str(ROOT/'reports/evaluation-fixture.json')],capture_output=True,text=True,timeout=180)
   assert evaluation.returncode==0,evaluation.stdout+evaluation.stderr
   results.append({'test':'Independent ranked retrieval, answer baseline and trajectory evaluation CLI','passed':True})
   REPORT.parent.mkdir(exist_ok=True);REPORT.write_text(json.dumps({'mode':info['verificationMode'],'realComponents':['Spring Boot HTTP','Spring Security','Spring Batch','H2 JDBC persistence','corrective workflow','review and release'],'notExercised':['PostgreSQL extensions','DMR','Docling service','cross-encoder','real-model semantic quality'],'checks':results,'passed':True},indent=2))
   print(json.dumps({'passed':len(results),'report':str(REPORT),'mode':info['verificationMode']}))
  except Exception:
   log.flush();log.seek(0);print(log.read()[-18000:]);raise
  finally:
   process.terminate()
   try:process.wait(timeout=45)
   except subprocess.TimeoutExpired:process.kill();process.wait()
   log.close()
if __name__=='__main__':main()
