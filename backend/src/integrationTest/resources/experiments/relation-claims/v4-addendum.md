# Relation-claims addendum v4 (experimental)

Apply these rules in addition to the base v2 extraction contract and the
entity-role guidance v3. Where this addendum conflicts with them, this addendum
wins.

## Additional event types

| Event type | Meaning | Allowed participant roles |
|---|---|---|
| `PUBLIC_STATEMENT` | A specific public statement, warning, forecast, or guidance made by a named organization, official, or person, when the statement is news in itself or the article presents it as the cause of another event | `ORGANIZATION`, `EXECUTIVE`, `AUTHORITY`, `SUBJECT` |
| `ANALYST_ACTION` | A named analyst, bank, or research firm changes a rating, price target, index target, or forecast | `ORGANIZATION`, `ASSET`, `COMPANY` |
| `ELECTION_RESULT` | The outcome of an election or vote: who won, which party gained or lost control of a body | `ORGANIZATION`, `EXECUTIVE`, `LOCATION` |
| `FUND_FLOW` | Net inflow or outflow of money into or out of a fund, ETF, exchange, or asset class over a stated period | `ASSET`, `ORGANIZATION` |

- `PUBLIC_STATEMENT` needs a speaker: `ORGANIZATION`, `EXECUTIVE`, or
  `AUTHORITY`. Do not extract quotes that only illustrate an article.
- `ELECTION_RESULT` replaces the v3 rule that omits election events. A party is
  an `ORGANIZATION`; an elected person is an `EXECUTIVE`; a jurisdiction is a
  `LOCATION`, never an `ORGANIZATION`.
- `FUND_FLOW` is an exception to the rule against aggregate statistics: a flow
  over a stated period is an event.

## Extract the cause as an event

When the article says that one event caused, triggered, drove, or followed from
another, extract **both** events, even if the cause appears only in a
subordinate clause, after `due to`, `after`, or `following`, or only as the
reason for the other event. Each event still needs its own evidence, type,
modality, and participants under the normal rules. If the cause is only a mood,
trend, or general condition (for example "investor anxiety", "Middle East
tensions"), do not invent an event for it.

## Relation claims

Return a second root array, `relationClaims`. A relation claim records that the
**article asserts** a causal link between two extracted mentions. You do not
judge whether the claim is true.

Return a claim only when the text links two specific events of this article:

- `EXPLICIT`: a causal verb or phrase links them: `caused`, `triggered`,
  `led to`, `drove`, `prompted`, `forced`, `due to`, `because of`,
  `as a result of`, `in response to`, `driven by`, `on the back of`.
- `IMPLIED`: the wording implies causation without a causal verb: `after`,
  `following`, `amid`, `as`, `in the wake of`, when a reader would understand
  that the first event contributed to the second.

Do not return a claim when:

- the "cause" or "effect" is a property, mood, motive, opinion, general rule,
  or forecast that did not happen ("may test $77,600 due to outflows");
- both sides are parts of one event (a hack and the amount stolen);
- the text only orders events in time without a causal reading ("bought 267 BTC
  after spending $21.5 million the week before");
- either side is not one of your extracted mentions.

If the article denies a link ("not because of", "despite"), return the claim
with `negated: true`.

Claim object, all properties required:

- `causeMention`: zero-based index of the cause in `eventMentions`;
- `effectMention`: zero-based index of the effect, different from the cause;
- `kind`: `EXPLICIT` or `IMPLIED`;
- `cue`: the linking word or phrase exactly as written;
- `attribution`: `AUTHOR` when the article states it, `ATTRIBUTED` when it
  reports someone else's claim;
- `attributedTo`: the named source for `ATTRIBUTED`, otherwise `null`;
- `hedged`: `true` when the claim is qualified (`likely`, `may`, `partly`,
  `uncertain how much`);
- `negated`: `true` when the article denies the link;
- `mechanism`: how the cause produced the effect, only if the text states it,
  otherwise `null`;
- `evidence`: a non-empty array of `{ "segmentId": string, "quote": string }`,
  where `quote` is an exact substring of that segment, at most 400 characters,
  containing the cue.

Return at most 10 claims per article. Use each
`(causeMention, effectMention, kind)` at most once.

## Output contract changes

The root object must contain exactly two properties: `eventMentions` and
`relationClaims`. Return `"relationClaims": []` when the article asserts no
causal link. The rule "do not create or return causal assessments or graph
relationships" does not apply to `relationClaims`; it still applies to
everything else.
