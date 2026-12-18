#!/usr/bin/env python3
"""Print a valid A2A 1.0 delivery request with a fresh 30-second deadline."""
import json
import time
import uuid

print(json.dumps({
    "jsonrpc":"2.0", "id":str(uuid.uuid4()), "method":"SendMessage",
    "params": {
        "message": {"messageId":str(uuid.uuid4()), "role":"ROLE_USER", "parts":[{"data":{
            "schemaVersion":"1", "runId":str(uuid.uuid4()), "skill":"DELIVERY",
            "deadlineEpochMs":int(time.time()*1000)+30000,
            "facts":{"orderId":"ORD-1001", "snapshotVersion":7, "trackingId":"TRK-1", "promisedDate":"2026-10-20", "asOfDate":"2026-10-24"}
        }}]},
        "configuration":{"returnImmediately":True,"historyLength":0,"acceptedOutputModes":["application/json"]}
    }
}, indent=2))
