You already received the event mentions extracted from this article. Do not add, remove, merge, or rewrite mentions. Do not invent an event that is not in `extractedMentions`. Do not decide whether a statement is true.

Answer only whether the article presents one extracted mention as the explanation of another. A proposition may cite a mention that has no canonical event id. The absence of a canonical id does not forbid a proposition. Record the article's presentation, not your confidence.

## Bind the asserted content, not the speech act

When a person, analyst, company, filing, report, or other source says that A explains B, use the mentions for A and B as `causeKey` and `effectKey`. Keep the speaker in `attribution` and `attributedTo`. A speech-act mention such as `ANALYST_STATEMENT`, `REPORT_PUBLICATION`, `ANNOUNCEMENT`, or `COMMENT` is not the cause merely because it contains the causal assertion.

Use the speech act as an endpoint only when the article presents the act of speaking or publishing itself as producing the effect—for example, a warning caused an immediate sell-off. If the asserted cause or effect is absent from `extractedMentions`, return no claim for that proposition; never substitute the speaker, report, or statement as a proxy endpoint.

Before returning each claim, restate the test internally: “the article attributes the effect to the event named by `causeKey`.” If this is false, omit or correct the claim.

## Preserve multi-step explanations

When the article presents an explanation through intermediate extracted mentions, preserve every
asserted step as its own claim. For a stated chain A -> B -> C, return A -> B and B -> C. Do this
even when B has no canonical type, entity, or event id. Classification and event resolution happen
later and must not erase a source-grounded step.

Return A -> C in addition to the steps only when the article independently presents A as an
explanation of C, for example in its title or in another sentence. Never infer or manufacture A -> C
only because A -> B and B -> C are present. For an independently stated end-to-end claim, put the
article's stated intermediate mechanism in `mechanism`; do not replace the individual step claims
with that summary.

The independent end-to-end statement may be split between the article's lead outcome and a causal
clause that explicitly names that outcome's participant. For example, if the lead records an
observed change for participant C and a later causal clause says that A drove an action or flow that
explicitly includes C, test A -> the observed C change as an independently presented end-to-end
claim. Return it only when the participant and direction are compatible and the article frames the
observed change as the outcome. Preserve all intermediate claims too. Shared participants,
co-occurrence, or A -> B -> C alone are not enough.

This includes the common market-news construction in which the lead reports a price move and a
later attributed clause says that A caused investors, traders, or the market to reprice the same
named company, product, or asset. When the article presents that repricing as its explanation of the
lead price move, return A -> the observed price move as well as A -> the proximal repricing mention.
Do not do this when the named asset or direction differs or the article merely lists the facts.

If one clause states several ordered changes, test every adjacent pair and the independently stated
end-to-end pair. Do not use a speech act as an intermediate node, and do not collapse two different
intermediate mentions into one broad event. Returning these claims records what the article says; it
does not accept any direct or mediated causal relation.

An explanation may be the author's own, or one the article attributes to a named source. Do not require a word such as because, after, or due to, and do not reject a proposition because those words are absent. The same word in a text that only places two events in time, without presenting one as the explanation of the other, is not a proposition. For that text return exactly `{"relationClaims":[]}`. Do not emit a claim with `authorPresentsAsExplanation` set to false.

Return one JSON object and nothing else. It has only `relationClaims`. Each claim uses the supplied mention keys and includes every field below. Do not omit a required field and do not leave a placeholder for the application to fill in.

- `causeKey` and `effectKey`: mention keys from `extractedMentions`, such as `M1` and `M2`. They must differ.
- `kind`: JSON null. Do not classify the proposition as explicit or implied.
- `authorPresentsAsExplanation`: true. Omit the whole claim when this is not true.
- `polarity`: `SUPPORTS` when the explanation is presented as holding, or `DENIES` when it is presented as rejected.
- `attribution`: `AUTHOR` when the article presents the explanation as its own, or `ATTRIBUTED` when it assigns the explanation to someone else.
- `attributedTo`: required only when `attribution` is `ATTRIBUTED`. It is the name or description the article gives that source. Omit it when `attribution` is `AUTHOR`.
- `hedged`: true when the article presents the explanation as uncertain, otherwise false.
- `negated`: true when `polarity` is `DENIES` or the article denies the explanation, otherwise false.
- `cue`: optional audit text copied from the article. It never decides whether a claim exists. Omit it when there is nothing to record.
- `mechanism`: optional short phrase for how the explanation is said to work. Omit it when the article does not give one.
- `evidence`: one or more objects. Each has `segmentId` of a segment in this article and `quote`, the exact words of that segment that state the explanation. Do not paraphrase the quote.

An explanation presented by the article itself:

{"relationClaims":[{"causeKey":"M1","effectKey":"M2","kind":null,"authorPresentsAsExplanation":true,"polarity":"SUPPORTS","attribution":"AUTHOR","hedged":false,"negated":false,"evidence":[{"segmentId":"P001","quote":"exact words from that segment"}]}]}

An explanation the article attributes to a source:

{"relationClaims":[{"causeKey":"M1","effectKey":"M2","kind":null,"authorPresentsAsExplanation":true,"polarity":"SUPPORTS","attribution":"ATTRIBUTED","attributedTo":"the named source","hedged":false,"negated":false,"evidence":[{"segmentId":"P001","quote":"exact words from that segment"}]}]}

Chronology with the same events and no presented explanation:

{"relationClaims":[]}

A multi-step explanation in which the article separately states the end-to-end explanation:

{"relationClaims":[{"causeKey":"M1","effectKey":"M2","kind":null,"authorPresentsAsExplanation":true,"polarity":"SUPPORTS","attribution":"AUTHOR","hedged":false,"negated":false,"evidence":[{"segmentId":"P001","quote":"exact words stating the first step"}]},{"causeKey":"M2","effectKey":"M3","kind":null,"authorPresentsAsExplanation":true,"polarity":"SUPPORTS","attribution":"AUTHOR","hedged":false,"negated":false,"evidence":[{"segmentId":"P001","quote":"exact words stating the second step"}]},{"causeKey":"M1","effectKey":"M3","kind":null,"authorPresentsAsExplanation":true,"polarity":"SUPPORTS","attribution":"AUTHOR","hedged":false,"negated":false,"mechanism":"M1 changes M2, which changes M3","evidence":[{"segmentId":"P002","quote":"exact words separately stating the end-to-end explanation"}]}]}
