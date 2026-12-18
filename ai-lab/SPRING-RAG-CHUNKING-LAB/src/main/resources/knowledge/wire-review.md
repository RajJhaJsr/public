# Wholesale Wire Review Manual

## New-beneficiary wire review

### Scope and hold condition

This fictional training procedure applies to outgoing USD wires. Hold a wire when the amount is at least USD 250,000 AND the beneficiary has received no completed payment from the same originating account during the preceding 90 days. ACH payments use their own procedure. The amount and lookback are illustrative teaching values, not a bank policy.

### Client callback verification

For client callback verification, call the client's registered contact using the telephone number maintained in the customer master. Record whether the client confirms the payment instruction. Do not use a replacement telephone number supplied in the payment message. A successful callback establishes one piece of evidence; continue with the other requirements in this section before recommending release.

### Release approval requirements

Before recommending release, the analyst must review the stated purpose of payment and record the supporting evidence in the case. Release requires approval from two different authorized reviewers. The investigation assistant explains these requirements and cannot authorize, cancel, or release payments.

### Negative-list override

A confirmed negative-list match prohibits release under this procedure regardless of the amount or successful customer verification. Escalate the case to Financial Crime Operations. A possible match must be investigated and resolved; it is not equivalent to a confirmed match.

## Wire review threshold reference

### Threshold table

The following illustrative thresholds apply to outgoing USD wires. Amounts are in USD; the historical window measures completed payments from the same originating account.

| Beneficiary category | Amount threshold | Historical window |
| --- | --- | --- |
| New beneficiary | USD 250,000 | 90 days |
| Existing beneficiary | USD 1,000,000 | 90 days |

Note: A confirmed negative-list match requires escalation regardless of the amount threshold. This small table is teaching data rather than a complete rule specification.

## Investigation evidence checklist

### Required case evidence

Keep this checklist with the case before requesting a release decision:

1. Record the transaction identifier, originating account, beneficiary, currency, and amount.
2. List triggered rules and the rule configuration version used at scoring time.
3. Record the screening result and distinguish possible from confirmed matches.
4. Record the client verification outcome and payment purpose review.
5. Record both reviewers' decisions and timestamps.

### Audit record

The case history must distinguish machine-generated explanations from human review comments. Preserve the source document version used for each explanation. A generated narrative is supporting material and is not itself evidence that an approval occurred.
