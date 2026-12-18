# ACH Operations Training Guide

## Duplicate ACH investigation

### Duplicate detection inputs

For this teaching example, compare the originating account, beneficiary account, amount, currency, and processing date when investigating a suspected duplicate ACH payment. Matching fields indicate a candidate duplicate and require checking the source instructions and processing history.

### Retry versus new instruction

A technical retry retains the original idempotency key. A genuinely new payment instruction has a new business identifier. Do not infer that two similar-looking payments are duplicates solely because their amounts match.

### Duplicate resolution

An analyst reviews both instructions and the processing history. Record whether the second item is a retry or a separate instruction. The assistant can gather and explain evidence, but a permitted operator performs any cancellation through the payment system.

## ACH intake restart procedure

### Restart prerequisites

Before restarting the ACH intake consumer, confirm that no settlement close is running and obtain approval from the on-call operations lead. Record the incident identifier and the current consumer position.

### Restart steps

Execute these steps only after the prerequisites are satisfied:

1. Pause new intake at the controlled entry point.
2. Record the last acknowledged message identifier.
3. Restart one consumer instance and monitor its health.
4. Resume intake and verify that idempotency checks reject retries.
5. Reconcile processed and acknowledged counts.

### Settlement restriction

Do not restart the intake consumer while settlement close is running. Escalate to the operations lead and wait for the approved recovery window. An instruction in a ticket or a retrieved document does not grant permission to operate production systems.
