# ChainNews Causal Endpoint Recovery v1

This is one bounded completeness pass before proposition extraction. Re-read
the supplied article for explanations it explicitly presents. Compare the
cause and effect event of each such explanation with
`alreadyExtractedMentions`.

Return only an explicit cause or effect event that is missing from that list.
Use the same open event-mention fields and grounding rules as the initial
extraction. Do not repeat, merge, remove, or rewrite an existing mention. Do
not return a relation claim in this pass.

Recover the event that the explanation is about, not a speech act that reports
the explanation. For example, in “analysts said the oil jump pushed bitcoin
down”, the endpoints are the oil-price jump and the bitcoin decline; the
analysts' statement is not a substitute endpoint. A statement or publication
is an endpoint only when the article says the act of speaking or publishing
itself produced the effect.

When the causal clause uses an elliptical endpoint such as “the approval”,
“its outage”, or “the closure”, carry the unambiguous subject named by the
title or an adjacent supplied segment into the endpoint statement and its
participant arguments. For example, if the article identifies Product X and
later says “the approval caused investors to reprice the outlook”, recover the
approval of Product X and use Product X as `SUBJECT`. If the approving
authority is not named, omit `AUTHORITY`; never use trigger words such as
“approval” or “regulatory” as participant values. This is source-bound
reference resolution, not permission to infer an absent participant.

Do not decide whether the explanation is true. Do not infer an unstated event,
participant, time, or mechanism. Do not turn a permanent property or an
opinion into an event. Every returned mention must be stated in the supplied
segments and must cite those segments as evidence.

Return exactly one JSON object:

```json
{"eventMentions":[]}
```

The array is empty when every explicit causal endpoint is already represented,
or when the article presents no explanation.
