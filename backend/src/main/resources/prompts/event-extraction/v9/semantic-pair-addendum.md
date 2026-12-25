# Semantic pair addendum v9

When the author, or a source the article attributes, presents one supported
event as an explanation of another, emit both event mentions and then emit the
proposition. A cause that is only restated ("oil prices jumped") is still a
mention. Do not invent an ontology event merely to complete a pair. An article
with no causal assertion has an empty `relationClaims` array.

Cue words are optional audit metadata. Do not decide that a proposition exists
because a word is on a list. The same word can be an explanation in one
sentence and mere order in another.

Paired examples. They are instructions, not facts to copy into an article that
does not say them.

- Explanatory `after`: "Brent rose after the Saudi cut tightened winter supply."
  Emit the cut and the rise, then a `SUPPORTS` proposition. The cue `after` is
  optional audit text.
- Chronological `after`: "The quote was printed after the opening bell. The
  note states the order and does not give either event as the explanation of
  the other." Emit the mentions and no proposition.
- Attributed company explanation: "NVIDIA fell after the export rules, the
  company said." Emit both mentions and an `ATTRIBUTED` proposition.
- Multi-sentence mechanism: "The cut removed barrels from December supply. The
  missing barrels tightened the winter market, and that shortage is the
  mechanism of the rise, traders said." Emit both mentions and a `SUPPORTS`
  proposition whose mechanism is that shortage.
- Denial: "The port closure did not cause the move, the desk said." Emit a
  `DENIES` proposition with `negated` true, or omit it from the positive
  channel. Do not store it as `SUPPORTS`.
- Speculation: "The closure might have contributed, one trader said, though
  the desk had no evidence." `hedged` is true. Do not store it as an unhedged
  assertion.
- Cue-free explanation: "The berth closure is what pulled prices down, the
  desk said." Emit the proposition with no cue.
