# Event extraction ontology v2

## Decision

The active extraction contract uses event ontology v2. It describes concrete
events rather than ingestion search topics and covers four domain areas:

1. finance and organizational activity;
2. information technology, including AI and cybersecurity;
3. regulation and law;
4. emergencies.

Search queries such as `artificial intelligence`, `bitcoin`, `cybersecurity`,
and `blockchain` are ingestion inputs. They are not article categories and do
not determine an `EventType`. One article can contain mentions from several
domain areas.

The target is to classify at least 80% of atomic event mentions in the selected
domains without mapping unsupported events to a misleading nearest type. This
is a design target, not a measured result. It must be confirmed on a labelled
corpus using the protocol below.

## Compatibility and versioning

- Existing v1 enum names remain unchanged because they are persisted in
  `event_mentions.event_type`.
- Ontology v2 is versioned independently of the [extraction prompts](../src/main/resources/prompts/event-extraction/)
  and [response schemas](../src/main/resources/schemas/event-extraction/).
  The v1 and v2 prompts and response schemas are deprecated and retained for replay.
- New v2 types are additive; the database column already stores a non-blank
  string and requires no destructive migration.
- Reprocessing with v2 creates a new extraction run because prompt and schema
  versions are part of the reproducibility key.

## Finance and organizational activity

| Event type | Boundary |
|---|---|
| `ACQUISITION` | Purchase of a company or asset by a buyer |
| `MERGER` | Combination without one clear buyer |
| `FUNDING` | Raising or providing funding |
| `PARTNERSHIP` | Agreement to cooperate |
| `CONTRACT_AWARD` | Award of a specific contract |
| `FINANCIAL_RESULTS` | Publication of financial results |
| `SECURITIES_OFFERING` | Offering shares, bonds, or other securities |
| `CAPITAL_DISTRIBUTION` | Dividend, buyback, or other return of capital |
| `CREDIT_RATING_CHANGE` | Credit-rating assignment, upgrade, or downgrade |
| `MARKET_MOVEMENT` | Significant price or index movement |
| `BANKRUPTCY` | Bankruptcy or start of bankruptcy proceedings |
| `LEADERSHIP_CHANGE` | Executive appointment, departure, or replacement |
| `WORKFORCE_RESTRUCTURING` | Layoff, mass hiring, or workforce restructuring |
| `FACILITY_OPENING` | Opening a business or infrastructure facility |
| `FACILITY_EXPANSION` | Material expansion of a facility |
| `FACILITY_CLOSURE` | Closure of a facility |

## Information technology

AI is a technology subdomain, not a separate event type. For example, releasing
an AI model is `TECHNOLOGY_RELEASE`, while funding its developer is `FUNDING`.

| Event type | Boundary |
|---|---|
| `TECHNOLOGY_RELEASE` | First public release of software, a model, device, or technology |
| `TECHNOLOGY_UPDATE` | Material update to an existing technology |
| `TECHNOLOGY_DEPRECATION` | Retirement or end of support |
| `TECHNOLOGY_ADOPTION` | Confirmed deployment or use by an adopter |
| `TECHNOLOGY_INTEGRATION` | Technical connection or interoperability |
| `RESEARCH_RESULT` | Concrete research finding or benchmark result |
| `SERVICE_OUTAGE` | Service unavailability or major degradation |
| `CYBER_ATTACK` | Attack on a system or organization |
| `DATA_BREACH` | Unauthorized disclosure or confirmed exposure of data |
| `VULNERABILITY_DISCLOSURE` | Discovery or disclosure of a specific vulnerability |
| `SECURITY_REMEDIATION` | Patch, mitigation, or vulnerability closure |

## Regulation and law

The lifecycle phases are separate event types because they occur at different
times and may have different participants and consequences.

| Event type | Boundary |
|---|---|
| `REGULATORY_PROPOSAL` | Formal proposal not yet adopted |
| `LAW_POLICY_CHANGE` | Adoption, amendment, or repeal of a binding rule |
| `REGULATORY_DECISION` | Approval, rejection, license, revocation, or ban |
| `REGULATORY_INVESTIGATION` | Investigation by an authority |
| `REGULATORY_ENFORCEMENT` | Fine, sanction, compulsory order, or enforcement action |
| `LEGAL_PROCEEDING` | Filing, ruling, settlement, dismissal, or appeal |

## Emergencies

| Event type | Boundary |
|---|---|
| `NATURAL_DISASTER` | Earthquake, flood, wildfire, or other natural disaster |
| `EXTREME_WEATHER` | Severe weather that is a distinct event |
| `ACCIDENT` | Transport, industrial, or other accidental incident |
| `INFRASTRUCTURE_FAILURE` | Failure or collapse of physical or utility infrastructure |
| `FIRE` | Structural, industrial, or vehicle fire; wildfire stays a natural disaster |
| `EXPLOSION` | Explosion incident |
| `HAZARDOUS_MATERIAL_RELEASE` | Spill, leak, or hazardous-substance release |
| `EVACUATION` | Organized evacuation |
| `PUBLIC_HEALTH_EMERGENCY` | Public-health emergency |

When the source separately asserts multiple events, extraction may return
multiple mentions. An explosion followed by a fire and evacuation is not forced
into one generic incident.

## Participant roles

The v2 contract adds source-bound roles needed by the expanded ontology:

- `ORGANIZATION` for symmetric merger and partnership participants;
- `AWARDER` and `CONTRACTOR` for contract awards;
- `RATING_AGENCY` and `RATED_ENTITY` for rating changes;
- `EXECUTIVE` and `WORKFORCE` for organizational changes;
- `ADOPTER` for technology adoption;
- `RESEARCHER` for research and vulnerability disclosures;
- `PLAINTIFF` and `DEFENDANT` for legal proceedings.

Roles remain optional. Extraction must never invent a participant absent from
the evidence. `EventTypeRolePolicy` defines the allowed role set for every type.

## Coverage validation protocol

Coverage is measured over atomic, valid event mentions, not articles:

```text
coverage = mentions mapped to a concrete EventType
           / all in-scope valid event mentions
```

Validation requires:

1. sample at least 500 mentions per domain area;
2. annotate the gold event boundary and type independently of model output;
3. mark unsupported mentions as `UNCLASSIFIED` in the evaluation dataset only;
4. do not add `OTHER` or `UNCLASSIFIED` to the production enum;
5. measure coverage per domain and overall;
6. inspect recurring unclassified clusters before adding a type;
7. accept the 80% claim only when the lower confidence bound is at least 80%.

This protocol prevents a catch-all value from creating artificial coverage and
keeps the production ontology explainable for later event resolution.

## Automatic-resolution identity roles

Extraction roles remain optional: a source-bound mention is stored even when
the article omits a participant. Automatic attachment has a stricter,
separately versioned contract. Policy `event-type-resolution-policy-v2`
supports all 42 event types. The original 18 requirements remain stable:

| Event type | `allOf` roles | `anyOf` roles |
|---|---|---|
| `ACQUISITION` | `BUYER`, `TARGET` | — |
| `FUNDING` | `RECIPIENT` | — |
| `FINANCIAL_RESULTS` | `COMPANY` | — |
| `SECURITIES_OFFERING` | `ISSUER` | — |
| `MARKET_MOVEMENT` | `ASSET` | — |
| `BANKRUPTCY` | `COMPANY` | — |
| `REGULATORY_INVESTIGATION` | `AUTHORITY`, `SUBJECT` | — |
| `FACILITY_CLOSURE` | `FACILITY` | — |
| `TECHNOLOGY_RELEASE` | `DEVELOPER`, `PRODUCT` | — |
| `SERVICE_OUTAGE` | `SERVICE` | — |
| `CYBER_ATTACK` | `TARGET` | — |
| `DATA_BREACH` | — | `TARGET` or `OPERATOR` |
| `NATURAL_DISASTER` | `LOCATION` | — |
| `ACCIDENT` | — | `VEHICLE` or `FACILITY` |
| `FIRE` | `FACILITY` | — |
| `EXPLOSION` | `FACILITY` | — |
| `EVACUATION` | `LOCATION` | — |
| `PUBLIC_HEALTH_EMERGENCY` | `LOCATION` | — |

Every `allOf` role must be present. An `anyOf` set requires at least one of its
roles. Satisfying this contract only makes a mention eligible for further
time, type, entity, role, and location checks; it does not prove event identity.

The other 24 ontology v2 types follow the requirements in
[EventTypeResolutionPolicy](../src/main/java/dev/vlfors/chainnews/events/internal/application/resolution/EventTypeResolutionPolicy.java).
`MERGER` and
`PARTNERSHIP` additionally require at least two distinct canonical
`ORGANIZATION` IDs.

If a required role or cardinality is absent, the identity-role check returns
`UNKNOWN`. It does not reject or delete the mention.
