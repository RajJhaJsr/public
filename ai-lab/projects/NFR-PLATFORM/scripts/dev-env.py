#!/usr/bin/env python3
"""Create local-only secrets and scoped one-hour JWTs. Never prints the secrets."""
import argparse, base64, hashlib, hmac, json, os, secrets, time
from pathlib import Path

def encode(data):
    return base64.urlsafe_b64encode(data).rstrip(b'=').decode()

def token(secret, subject, scopes):
    now=int(time.time())
    header=encode(json.dumps({'alg':'HS256','typ':'JWT'},separators=(',',':')).encode())
    body=encode(json.dumps({'iss':'nfr-local','aud':'nfr-platform','sub':subject,'tenant':'acme','scope':scopes,'iat':now,'exp':now+3600},separators=(',',':')).encode())
    payload=header+'.'+body
    return payload+'.'+encode(hmac.new(secret.encode(),payload.encode(),hashlib.sha256).digest())

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--refresh',action='store_true');args=parser.parse_args()
    path=Path('.env')
    if path.exists() and not args.refresh:
        raise SystemExit('.env exists. Use --refresh to renew tokens while preserving secrets.')
    values={}
    if path.exists():
        for line in path.read_text().splitlines():
            if '=' in line and not line.startswith('#'):
                key,value=line.split('=',1);values[key]=value.strip('"\'')
    values.setdefault('NFR_AUTH_SECRET',secrets.token_urlsafe(48));values.setdefault('NFR_DB_PASSWORD',secrets.token_urlsafe(24))
    for key,subject,scopes in [('NFR_ANALYST_TOKEN','analyst','investigate review'),('NFR_REVIEWER_TOKEN','reviewer','approve review'),('NFR_OPS_TOKEN','operator','operate investigate review'),('NFR_MCP_TOKEN','policy-service','policy.read')]:
        values[key]=token(values['NFR_AUTH_SECRET'],subject,scopes)
    path.write_text('# Local demo only. Excluded from source control.\n'+''.join(f'{k}={v}\n' for k,v in values.items()))
    try:os.chmod(path,0o600)
    except OSError:pass
    print('Development environment ready. Tokens expire in one hour. No secrets printed.')

if __name__=='__main__':main()
