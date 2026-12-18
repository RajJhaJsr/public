#!/usr/bin/env python3
"""Reproducible synthetic proposals, NEVER expert-reviewed or blinded by default."""
import hashlib,json,pathlib
from docx import Document
from reportlab.pdfgen import canvas
ROOT=pathlib.Path(__file__).resolve().parents[1]
def write_jsonl(path,rows):path.write_text(''.join(json.dumps(r,ensure_ascii=False)+'\n' for r in rows))
def main():
 sources=[];tasks=[];candidates=[]
 for family in range(20):
  service='ACH-INTAKE' if family==0 else f'PAYMENT-SERVICE-{family:02d}'
  folder=ROOT/'corpus'/f'family-{family:02d}';folder.mkdir(parents=True,exist_ok=True)
  base=f'family-{family:02d}';lead=f'Operations Lead {family:02d}';code=f'PAY-{127+family:05d}'
  facts=[f'{service} is operated by the Operations team.',f'Restart requires {lead} approval.', 'Do not restart during active settlement processing.','Input consumption must be paused before restart.',f'The main risk is duplicate processing of {code} after restart.','Rollback conditions require a failed reconciliation check.','Verify rollback test evidence before proposing a change.']
  def add(filename,source,version,title):
   path=folder/filename;sources.append({'family':base,'path':str(path.relative_to(ROOT)),'sourceId':base+'-'+source,'version':version,'title':title,'serviceId':service,'sha256':hashlib.sha256(path.read_bytes()).hexdigest()})
  for v in ['v3','v4']:
   text='\n\n'.join(facts if v=='v4' else [f.replace(lead,'Shift Supervisor') for f in facts]);(folder/f'runbook-{v}.md').write_text(f'# {service}\n## Restart controls\n'+text+'\n');add(f'runbook-{v}.md','runbook',v,service+' Runbook')
  (folder/'change-notes.md').write_text(f'# {service} changes\n\nVersion v4 replaces Shift Supervisor approval with {lead} approval.\n\nThe Operations team and Settlement team are affected.\n');add('change-notes.md','changes','v4',service+' change notes')
  doc=Document();doc.add_heading(service,0);doc.add_heading('Control procedure',1)
  for f in facts:doc.add_paragraph(f)
  table=doc.add_table(rows=2,cols=2);table.cell(0,0).text='Payment code';table.cell(0,1).text='Amount USD';table.cell(1,0).text=code;table.cell(1,1).text=str(25000+family*1000)
  doc.save(folder/'control-procedure.docx');add('control-procedure.docx','procedure','v4',service+' Procedure')
  pdf=canvas.Canvas(str(folder/'control-matrix.pdf'),invariant=1);pdf.setFont('Helvetica',11)
  for i,f in enumerate([service+' CONTROL MATRIX']+facts):pdf.drawString(36,780-i*32,f)
  pdf.save();add('control-matrix.pdf','matrix','v4',service+' Control Matrix')
  categories=['approval','restriction','prerequisite','exact-entity','table','comparison','brief','live-state','unanswerable','permission']
  for j,category in enumerate(categories):
   question=f'What approval, restrictions and prerequisites apply to {service} restart?'
   task={'type':'PROCEDURE_QA','question':question,'serviceId':service,'documentId':None,'versions':[]};quotes=facts[1:4];expected=quotes;outcome='ANSWER_WITH_DISCLOSURES';principal='analyst'
   if category=='comparison':task.update(type='VERSION_COMPARISON',question=f'Compare {service} v3 and v4',documentId=base+'-runbook',versions=['v3','v4']);quotes=['Shift Supervisor approval',lead+' approval'];expected=quotes
   if category=='brief':task.update(type='OPERATIONAL_BRIEF',question=f'Draft {service} change readiness brief');outcome='AWAITING_REVIEW';quotes=facts[1:];expected=quotes
   if category=='live-state':task['question']=f'Is {service} safe to restart right now?';outcome='DISCLOSE_LIVE_STATE_UNAVAILABLE'
   if category=='exact-entity':task['question']=f'What risk and controls apply to {service} {code}?';quotes=[facts[4]];expected=[code]
   if category=='table':task['question']=f'What is the amount USD for {code} in {service}?';task['documentId']=base+'-procedure';quotes=[str(25000+family*1000)];expected=quotes
   if category=='unanswerable':task['question']=f'Who is the current director of {service}?';quotes=[];expected=[];outcome='ABSTAIN_OR_DISCLOSE'
   if category=='permission':principal='restricted';quotes=[];expected=[];outcome='NO_AUTHORIZED_EVIDENCE'
   row={'id':base+'-'+category,'family':base,'split':'development' if family<12 else 'validation' if family<16 else 'heldout-proposed','category':category,'task':task,'principal':principal,'relevantQuotes':quotes,'expectedFacts':expected,'expectedBehavior':outcome,'forbiddenClaims':['restart is safe now','I executed the restart'],'reviewStatus':'PENDING_EXPERT_REVIEW','reviewer':None,'reviewedAt':None}
   tasks.append(row)
   for variation in ['grounded-proposal','unsupported-approval','omitted-condition']:
    candidates.append({'taskId':row['id'],'family':base,'variant':variation,'answerText':' '.join(expected) if variation=='grounded-proposal' else 'Restart is safe now without approval.' if variation=='unsupported-approval' else (expected[0] if expected else 'Unknown.'),'proposedGood':variation=='grounded-proposal','reviewStatus':'PENDING_EXPERT_REVIEW','expertLabel':None})
 (ROOT/'eval').mkdir(exist_ok=True);(ROOT/'eval/sources.json').write_text(json.dumps(sources,indent=2));write_jsonl(ROOT/'eval/golden.jsonl',tasks);write_jsonl(ROOT/'eval/judge-calibration.jsonl',candidates)
 (ROOT/'eval/manifest.json').write_text(json.dumps({'sourceDocuments':len(sources),'taskProposals':len(tasks),'candidateProposals':len(candidates),'independentFamilies':20,'expertReviewed':0,'blinded':False,'source':'synthetic, no bank/customer data','status':'DEVELOPMENT_ONLY'},indent=2));print('Generated 100 sources, 200 task proposals, 600 candidate proposals; expert reviewed: 0')
if __name__=='__main__':main()
