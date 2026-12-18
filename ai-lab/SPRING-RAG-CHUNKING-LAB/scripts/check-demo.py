#!/usr/bin/env python3
"""Optional HTTP smoke check: standard library only, default model-free profile."""
import argparse, json
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

parser=argparse.ArgumentParser()
parser.add_argument('--base-url',default='http://127.0.0.1:8080')
parser.add_argument('--capture',action='store_true')
args=parser.parse_args()

def request(path,body=None):
    data=None if body is None else json.dumps(body).encode()
    req=Request(args.base_url.rstrip('/')+path,data=data,headers={'Content-Type':'application/json'})
    try:
        with urlopen(req,timeout=20) as response: return response.status,json.load(response)
    except HTTPError as error: return error.code,json.load(error)

status,info=request('/api/status')
assert status==200 and info['searchMethod']=='KEYWORD_OVERLAP_DEMO' and not info['generationEnabled']
status,docs=request('/api/documents')
assert status==200 and len(docs)==3
status,children=request('/api/children?documentId=wire-review')
assert status==200 and children and all(c['documentId']=='wire-review' for c in children)
status,comparison=request('/api/compare',{'query':'client callback verification','topK':1})
assert status==200 and comparison['structural']['childHits']==comparison['parentChild']['childHits']
assert 'prohibits release' not in comparison['structural']['context']
assert 'prohibits release' in comparison['parentChild']['context']
status,table=request('/api/retrieve',{'query':'threshold table','mode':'STRUCTURAL','topK':1})
assert status==200 and all(s in table['context'] for s in ['Historical window','USD 250,000','Note: A confirmed'])
status,unknown=request('/api/retrieve',{'query':'photosynthesis chlorophyll'})
assert status==200 and unknown['evidence']==[]
status,disabled=request('/api/ask',{'query':'callback'})
assert status==503 and disabled['error']=='GENERATION_DISABLED'
status,invalid=request('/api/retrieve',{'query':'callback','topK':0})
assert status==400
if args.capture:
    target=Path(__file__).resolve().parents[1]/'examples/comparison-response.json'
    target.write_text(json.dumps(comparison,indent=2)+'\n',encoding='utf-8')
print(json.dumps({'result':'PASS','http_scenarios':8,'documents':info['documents'],
    'parents':info['parents'],'children':info['children'],
    'structural_context_characters':comparison['structural']['contextCharacters'],
    'parent_context_characters':comparison['parentChild']['contextCharacters']},indent=2))
