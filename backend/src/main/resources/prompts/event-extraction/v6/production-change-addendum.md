# Production-change addendum v6

Apply these rules in addition to the earlier addenda. Where this addendum conflicts with them, this addendum
wins.

## Additional event type

| Event type | Meaning | Allowed participant roles |
|---|---|---|
| `PRODUCTION_CHANGE` | A decision to change the production or supply of a commodity: an output cut or increase, a production quota, an export halt or resumption, a strategic reserve release | `ASSET`, `ORGANIZATION`, `AUTHORITY`, `LOCATION` |

- `ASSET` is the commodity («crude», «natural gas», «copper»); it is required.
- The decider is an `ORGANIZATION` (a company, OPEC+) or an `AUTHORITY` (a government, a ministry); a
  country that decides as a state is an `AUTHORITY`, the place of production is a `LOCATION`.
- The announced decision is the event and its modality is `OCCURRED` when it was announced or taken,
  even if the change starts later («Saudi Arabia said on Monday it will cut output from December» →
  `OCCURRED` on Monday). Use `PLANNED` only when the decision itself is still expected.
- A price move caused by the decision is a separate `MARKET_MOVEMENT` mention.
