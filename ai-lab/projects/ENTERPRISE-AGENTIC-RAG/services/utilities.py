"""Preloaded native tokenizers and a local cross-encoder; never silently truncates inputs."""
import os,threading
from fastapi import FastAPI,HTTPException
from pydantic import BaseModel,Field
from transformers import AutoTokenizer,AutoModelForSequenceClassification
import torch

os.environ['HF_HUB_OFFLINE']='1';os.environ['TRANSFORMERS_OFFLINE']='1'
app=FastAPI(docs_url=None,redoc_url=None)
paths={r:os.environ[r.upper()+'_TOKENIZER_PATH'] for r in ['generator','judge','embedding']}
tokenizers={r:AutoTokenizer.from_pretrained(p,local_files_only=True,trust_remote_code=False) for r,p in paths.items()}
rerank_path=os.environ['RERANKER_PATH'];rerank_tokenizer=AutoTokenizer.from_pretrained(rerank_path,local_files_only=True,trust_remote_code=False)
rerank_model=AutoModelForSequenceClassification.from_pretrained(rerank_path,local_files_only=True,trust_remote_code=False).eval()
gate=threading.BoundedSemaphore(1)
class Tokens(BaseModel):
 role:str
 text:str|None=Field(default=None,max_length=100000)
 messages:list[dict[str,str]]|None=None
class Pairs(BaseModel):
 query:str=Field(max_length=3000)
 passages:list[str]=Field(max_length=40)
@app.get('/health')
def health():return {'status':'ready','roles':list(paths),'offline':True}
@app.post('/tokens')
def count(request:Tokens):
 if request.role not in tokenizers:raise HTTPException(400,'UNKNOWN_TOKENIZER')
 tokenizer=tokenizers[request.role]
 if request.messages is not None:
  # Template/options must match the pinned DMR artifact. Contract tests detect mismatches.
  if len(request.messages)>8 or sum(len(m.get('content','')) for m in request.messages)>100000:raise HTTPException(400,'PROMPT_LIMIT')
  ids=tokenizer.apply_chat_template(request.messages,tokenize=True,add_generation_prompt=True,enable_thinking=False)
 else:ids=tokenizer.encode(request.text or '',add_special_tokens=True)
 return {'tokens':len(ids)}
@app.post('/rerank')
def rerank(request:Pairs):
 if not gate.acquire(blocking=False):raise HTTPException(429,'RERANK_CAPACITY')
 try:
  pairs=[[request.query,p] for p in request.passages]
  if any(len(p)>20000 for p in request.passages):raise HTTPException(400,'PAIR_SIZE')
  for pair in pairs:
   if len(rerank_tokenizer(*pair,add_special_tokens=True,truncation=False)['input_ids'])>8192:raise HTTPException(422,'PAIR_TOKEN_LIMIT')
  encoded=rerank_tokenizer(pairs,padding=True,truncation=False,return_tensors='pt')
  with torch.no_grad():scores=rerank_model(**encoded).logits.view(-1).float().tolist()
  return {'scores':scores}
 finally:gate.release()
