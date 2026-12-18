# Statistical Anomaly Feature Handbook

## Historical feature definitions

### Ninety-day amount baseline

The amount baseline summarizes completed outgoing payments over the previous 90 days, ending before the scoring event. Compare only compatible currencies or apply the approved conversion convention. Exclude the payment currently being scored from the historical reference population.

### HBOS amount score

Histogram-Based Outlier Scoring (HBOS) uses histogram density to identify unusual values. In this teaching system a larger amount score represents a rarer amount relative to the reference population. An HBOS score is an anomaly signal, not a calibrated probability of fraud.

### Baseline limitations

Record the baseline version, observation count, window end, and data freshness. Sparse history, seasonality, and changes in client activity can produce unusual scores without fraud. Analysts need other evidence before reaching a decision.

## Streaming feature definitions

### Five-minute payment count

Count accepted payment events for the originating account during the preceding five-minute event-time window. State explicitly whether the current payment is included. This teaching specification excludes the current payment. Deduplicate retried events using their business event identifier.

### Freshness metadata example

This is an illustrative response shape, not an actual customer's data:

```json
{
  "accountAlias": "TRAINING-001",
  "window": "PT5M",
  "paymentCount": 7,
  "includesCurrentPayment": false,
  "featureVersion": "v1"
}
```

### Interpretation

Fetch current feature values from the feature service or database. This handbook explains definitions; it cannot supply live counts, balances, or screening results. Use controlled SQL or API tools for current facts.
