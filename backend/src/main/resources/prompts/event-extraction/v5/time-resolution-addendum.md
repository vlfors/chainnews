# Time-resolution addendum v5

Apply these rules in addition to the base v2 contract, the v3 entity-role
guidance and the v4 relation-claims addendum. Where this addendum conflicts with
them, this addendum wins. They only change how `time` is filled; the event
itself, its type, statement and participants follow the earlier rules.

## Look for the event time in the whole article

`UNKNOWN` means the article states no time for this event anywhere. Before you
choose `UNKNOWN`, look beyond the sentence that states the event:

- the sentences and paragraphs before it, where a news article often sets the
  day once ("On Tuesday, the regulator ...") and then continues without
  repeating it;
- the lead paragraph and a dateline at the start of the text
  ("WASHINGTON, Nov 10 (Reuters) -") when the article reports this event as
  that day's news.

When the time comes from another segment, put that segment's id in
`time.segmentId` and also add it to the mention's `evidence` array. The
`expression` must still occur verbatim in that segment.

Do not use a byline, author line, "Published", "Updated" or "min read" line as
the event time: it is the publication time of the article, not the time of the
event.

## Resolve partial and relative dates against `publishedAt`

- A date without a year ("on March 30", "Nov. 11") is the latest such date on
  or before `publishedAt` for an event that already happened, and the nearest
  such date on or after `publishedAt` for a planned event. Use `EXACT` with
  `DAY` granularity and the full `yyyy-MM-dd` value.
- A weekday ("on Monday") is the latest such day on or before `publishedAt`
  for an event that already happened, and the next such day for a planned
  event. Use `EXACT` with `DAY` granularity.
- "today", "yesterday", "tomorrow" are relative to `publishedAt`. Use `EXACT`
  with `DAY` granularity.
- A statement reported with its day ("said on Nov. 11", "announced Monday") is
  `EXACT` for the statement event.
- A month or year without a day ("in March", "in 2025") is `EXACT` with
  `MONTH` or `YEAR` granularity.

## Keep background facts unknown

Long-past or general facts mentioned as background ("Ethereum moved to
staking", "the GENIUS Act was passed") keep `UNKNOWN` unless the article gives
their time. Never assign the publication day to an event only because the
article was published that day.
