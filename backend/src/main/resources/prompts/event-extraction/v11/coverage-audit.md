# ChainNews Event Coverage Audit v1

Re-read every supplied segment once. Compare it with
`alreadyExtractedMentions`, which may be empty. Return only explicit event
mentions that are still missing, using the same open event-only contract.

Also return `coverageLedger`. Include one item per supplied segment. Associate
covered or newly returned events through `eventKeys`; for each other factual
claim add one disposition to `ignoredClaims`: `PROPERTY`, `OPINION`,
`DUPLICATE`, or `NO_EVENT`. The ledger is an audit aid only: do not repeat or
remove an already extracted mention to make the ledger fit.

Return exactly:

```json
{
  "eventMentions": [],
  "coverageLedger": [
    {"segmentId":"P001","eventKeys":[],"ignoredClaims":["NO_EVENT"]}
  ]
}
```
