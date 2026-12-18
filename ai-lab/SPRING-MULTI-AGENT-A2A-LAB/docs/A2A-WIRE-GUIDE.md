# A2A: the wire contract you can inspect

This lab pins A2A **1.0** and the official Java SDK **1.4.0.Final**. Do not mix its PascalCase operation names and `ROLE_USER`/`TASK_STATE_*` enums with older 0.3 examples using `message/send`, `role: user` and `kind: data`.

The Spring adapter implements discovery, `SendMessage`, `GetTask` and `CancelTask`. It uses the SDK's real message/card/task/artifact types and JSON codec. Java integration tests call the server through the official SDK `Client`, independently of our gateway.

This is a documented **subset**, not a full A2A server implementation or certification. Streaming, subscriptions, task listing, push notifications and extended cards are not implemented. The card advertises streaming and push as false. Unsupported operations return explicit protocol errors. This is useful for learning the boundary; adopt a maintained full server integration when broader interoperability is required.

## Agent card: capability discovery

```bash
curl -s http://127.0.0.1:8081/.well-known/agent-card.json
```

Important fields in the returned card:

```json
{
  "name": "delivery specialist",
  "version": "1.0.0",
  "supportedInterfaces": [
    {"protocolBinding":"JSONRPC","url":"http://127.0.0.1:8081/a2a","protocolVersion":"1.0"}
  ],
  "capabilities": {"streaming":false,"pushNotifications":false},
  "defaultInputModes": ["application/json"],
  "defaultOutputModes": ["application/json"],
  "skills": [
    {"id":"DELIVERY","name":"delivery investigation","description":"Accepts a WorkOrder v1 DataPart","tags":["read-only","learning"]}
  ]
}
```

The real card also includes its description and any SDK-default fields. `version` is our agent/application version; `protocolVersion` is the A2A interface version. These are different versioning concerns.

The skill description tells another application what this agent can do, but the application contract still matters. This agent accepts a `WorkOrder` JSON payload; it does not claim to interpret arbitrary text or files. A2A standardizes the envelope, not every domain-specific schema inside it.

## Send a scoped task

Use the helper to create a valid future deadline and fresh IDs:

```bash
python3 scripts/make-a2a-request.py > examples/generated-request.json
curl -s http://127.0.0.1:8081/a2a \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' \
  --data-binary @examples/generated-request.json
```

The request has this structure. `deadlineEpochMs` must be a future timestamp within two minutes of the remote server's clock, so use the helper rather than copying a stale timestamp:

```json
{
  "jsonrpc": "2.0",
  "id": "rpc-request-1",
  "method": "SendMessage",
  "params": {
    "message": {
      "messageId": "logical-message-1",
      "role": "ROLE_USER",
      "parts": [{
        "data": {
          "schemaVersion": "1",
          "runId": "11111111-1111-4111-8111-111111111111",
          "skill": "DELIVERY",
          "deadlineEpochMs": 0,
          "facts": {
            "orderId": "ORD-1001",
            "snapshotVersion": 7,
            "trackingId": "TRK-1",
            "promisedDate": "2026-10-20",
            "asOfDate": "2026-10-24"
          }
        }
      }]
    },
    "configuration": {
      "returnImmediately": true,
      "historyLength": 0,
      "acceptedOutputModes": ["application/json"]
    }
  }
}
```

The `0` above is intentionally an invalid placeholder. The helper replaces it with a valid value. On a first message, omit `taskId` and `contextId`; the specialist creates them. Empty optional strings from ProtoJSON clients are also accepted as absent.

The A2A fields are `messageId`, `role`, `parts`, `configuration`, and the outer JSON-RPC envelope. The fields inside `data` (`WorkOrder`) belong to **our application**, not the A2A specification.

The send response contains a task inside the result wrapper:

```json
{
  "jsonrpc": "2.0",
  "id": "rpc-request-1",
  "result": {
    "task": {
      "id": "remote-task-id",
      "contextId": "remote-context-id",
      "status": {"state":"TASK_STATE_SUBMITTED","timestamp":"2026-10-30T00:00:00Z"}
    }
  }
}
```

This is a shape example, not a captured response. Actual IDs/timestamps differ. The first returned state may already be working or completed because execution is asynchronous. The response can also contain scoped history/metadata; `GetTask` honors the requested history length.

## Poll, read the artifact, or cancel

```json
{
  "jsonrpc":"2.0",
  "id":"poll-1",
  "method":"GetTask",
  "params":{"id":"REPLACE_WITH_REMOTE_TASK_ID","historyLength":0}
}
```

`GetTask` returns the task directly under `result`. On `TASK_STATE_COMPLETED`, `artifacts[0].parts[0].data` contains our `Finding` schema. Task status is a protocol lifecycle signal; `refundEligible` inside that finding is a business fact. Do not confuse them.

```json
{
  "jsonrpc":"2.0",
  "id":"cancel-1",
  "method":"CancelTask",
  "params":{"id":"REPLACE_WITH_REMOTE_TASK_ID"}
}
```

Cancellation can succeed only while the task is cancelable. A task that already completed returns a task-not-cancelable error. The coordinator therefore records whether cancellation was acknowledged or remained unconfirmed.

## Resume missing input

`ORD-1005` has no tracking reference. Its delivery task reaches `TASK_STATE_INPUT_REQUIRED` with an agent status message. The app supports one follow-up message carrying:

- A new `messageId`.
- The existing `taskId` and `contextId` on the A2A message.
- The same `runId` and `orderId` inside `WorkOrder`.
- A corrected `DeliveryContext`, with `trackingId: TRK-5`, and a fresh bounded deadline.

The task then returns to submitted/working and can complete. Its task and context IDs remain unchanged. A follow-up cannot switch orders or resume a terminal task. See the executable follow-up unit test for the exact builder calls. The coordinator's previously returned report is a snapshot and is not automatically rewritten by this low-level continuation.

## Error and transport boundaries

| Situation | Result |
|---|---|
| Invalid JSON | JSON-RPC parse error; `id:null` |
| Wrong protocol version | `VersionNotSupportedError` |
| Unknown method | `MethodNotFoundError` |
| Invalid/excessive application context | `InvalidParamsError` |
| Task absent | `TaskNotFoundError` |
| Cancel terminal task | `TaskNotCancelableError` |
| Streaming/listing unsupported | `UnsupportedOperationError` |
| Push configuration unsupported | `PushNotificationNotSupportedError` |
| Task map full | Lab-specific capacity error `-32050` |

JSON-RPC errors are returned as error envelopes; HTTP success alone does not mean the agent succeeded. The app-facing coordinator API separately uses HTTP 202/400/404/409/503 semantics.

`SendMessage` without `returnImmediately:true` waits for completion/input-required up to the configured bounded wait, then returns the current task if still running. The normal lab gateway always requests an immediate task and explicitly polls. There is no streaming path.

This adapter is single-user and loopback-only. Task IDs, run IDs, trace headers and agent cards provide correlation/discovery, not authorization. There is no OIDC, TLS termination, tenant isolation or task ownership enforcement in this lesson.

## A2A compared with MCP

| Boundary | Natural fit |
|---|---|
| Delegate an investigation goal to another independently deployed agent | A2A task/message/artifact |
| Let an agent invoke a database lookup or another tool with a schema | MCP or an ordinary typed service/tool adapter |
| Coordinate deadlines, dependencies, retries and completeness | Application workflow/runtime |

This project does not add MCP because the local fixture reads are ordinary Java methods. You could expose the shipment lookup via MCP later without replacing the A2A conversation between coordinator and delivery agent.
