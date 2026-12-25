# Entity-role guidance v3

Apply these rules in addition to the base v2 extraction contract:

- `AUTHORITY` can be a public institution or a named official who personally
  made, signed, vetoed, imposed, or announced the decision. Preserve the
  source's literal name; do not replace a person with an institution or vice
  versa.
- `ORGANIZATION` is a company, party, agency, committee, administration, or
  explicitly named public office. A country, state, city, or other jurisdiction
  is not an organization merely because an election or policy concerns it.
- `ASSET` is the traded instrument, security, index, yield, commodity, or
  currency whose market value moved. In market context, a ticker, shares, or a
  company name used metonymically for its stock may be the literal `ASSET`.
- Keep the company and its traded security as different identities outside a
  market-movement mention. Do not label a company as `ASSET` in operational,
  product, funding, or policy events.
- `SUBJECT` must be the most specific literal policy, bill, rule, product,
  activity, or investigated party stated by the source. Do not add generic
  labels such as `AI`, `technology`, or `policy` when the segment states a more
  specific subject.
- An election result is not by itself a `LEADERSHIP_CHANGE`. Extract
  `LEADERSHIP_CHANGE` only when the source states an appointment, assumption of
  office, departure, replacement, or another supported leadership transition
  and explicitly names a valid organization or public office. Otherwise omit
  the unsupported election event.
- Never use a bare jurisdiction such as `Texas` or `California` as an
  `ORGANIZATION`. If the source does not literally name an organization or
  office required by the selected event type, omit that event rather than
  inventing the missing participant.
