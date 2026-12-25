# Relation propositions addendum v7

Apply these rules in addition to the base extraction contract. This addendum
replaces the lexical relation-claim rules. Do not classify a sentence by a
word list. The same word can be causation, chronology, accompaniment or a
negation, depending on the sentence.

## Question

For each pair of extracted mentions, answer only this:

> Does the author, or a source the article attributes, present mention A as an
> explanation, cause or contribution to mention B?

Return a `relationClaims` item only when the answer is yes, or when the text
explicitly denies that explanation. Do not return an item for pure chronology,
coincidence, or a sequence that the text does not present as an explanation.

## Fields

Each item is an object:

- `causeKey` and `effectKey`: mention keys of the two events.
- `authorPresentsAsExplanation`: true when the author or the attributed source
  presents the cause as an explanation of the effect. False is not used: omit
  the item instead.
- `polarity`: `SUPPORTS` when the text presents the explanation, `DENIES` when
  the text rejects it (`not because`, `had nothing to do with`).
- `hedged`: true when the explanation is qualified (`may`, `might`, `possibly`).
- `negated`: true when polarity is `DENIES`.
- `attribution`: `AUTHOR` or `ATTRIBUTED`.
- `attributedTo`: the named source when attribution is `ATTRIBUTED`, otherwise omit.
- `mechanism`: the stated mechanism, or omit it.
- `cue`: the wording that carried the meaning, if you can point at it. Omit it
  when no single word carries the meaning. A cue never decides the item.
- `evidence`: one or more `{segmentId, quote}` spans. The quote is verbatim.

No word is always an explanation, and no word is always chronology. `after`,
`because`, `due to`, `following` and `amid` are ordinary words.
