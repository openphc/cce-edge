# Architecture

## 1. Components

### 1.1 The network view

The components follow the reference component architecture: each participating facility runs one infrastructure with its HMIS, its Beckn implementation, one ONIX and one CCE Edge. ONIX carries two families of methods:

- **Beckn methods** (`select`, `init`, `confirm`, `status` and the rest), between the HMIS's Beckn implementation and the network;
- **Sygnal methods** (deviation, policy), between the CCE Edge and the network. A deviation raised against the facility is the exception: ONIX delivers it to the HMIS, which acts on it and answers (D-23).

ONIX also feeds the CCE Edge the hand-off events of the Beckn methods it carries. A deviation that is still open when its grace period ends is escalated to the centre's Case Management, which in the reference architecture sends **Emit** to the HMIS systems.

```mermaid
flowchart LR
  subgraph CENTRE["Centre: a dummy participant in this work"]
    CM["Case Management (Deviation Collector)"]
    POL["Policy"]
  end
  subgraph SA["Seeker infrastructure (e.g. Spice)"]
    HA["HMIS + Beckn implementation"]
    OA["ONIX"]
    EA["CCE Edge"]
  end
  subgraph PB["Provider infrastructure (e.g. OpenMRS)"]
    HB["HMIS + Beckn implementation"]
    OB["ONIX"]
    EB["CCE Edge"]
  end
  HA <-->|"Beckn methods; deviations received"| OA
  OA -->|"hand-off events"| EA
  EA <-->|"Sygnal methods"| OA
  HB <-->|"Beckn methods; deviations received"| OB
  OB -->|"hand-off events"| EB
  EB <-->|"Sygnal methods"| OB
  OA <==>|"Beckn methods + deviation"| OB
  OA -.->|"escalated deviation"| CM
  CM -.->|"Emit"| OA
  CM -.->|"Emit"| OB
  POL -.->|"policy"| OA
```

This work builds the CCE Edge box and configures ONIX. The centre, drawn dashed, is not built: a dummy participant stands in for Case Management, and sends no Emit (D-7). Plans posted at each edge take the place of Policy (D-17). Only the seeker's edge raises deviations (D-8).

### 1.2 Inside one infrastructure

```mermaid
flowchart TB
  HMIS["HMIS + Beckn implementation"]
  ONIX["ONIX"]
  subgraph EDGEBOX["CCE Edge"]
    COL["beckn-cce-converter (new)"]
    subgraph EDGE["cce-edge service"]
      INT["Intake: POST /edge/v1/events (new)"]
      MAT["Matcher engine (reused)"]
      SLA["SLA evaluator (reused)"]
      PRO["Protocol service (reused)"]
      NOT["Deviation notifier + outbox (new)"]
      SIN["on_flag receipt (new)"]
    end
    DB[("PostgreSQL")]
  end
  HMIS <-->|"Beckn methods"| ONIX
  ONIX -->|"sygnal/deviation/flag received"| HMIS
  HMIS -->|"sygnal/deviation/on_flag"| ONIX
  ONIX -->|"hand-off events: OTLP audit records"| COL
  COL -->|"POST /edge/v1/events"| INT
  INT --> MAT
  PRO --> DB
  MAT --> DB
  SLA --> DB
  NOT --> DB
  NOT -->|"sygnal/deviation/flag"| ONIX
  ONIX -->|"sygnal/deviation/on_flag"| SIN
  SIN --> DB
```

ONIX is one component, as in the reference architecture, with four modules inside (D-22). The settings the edge needs are in [beckn-cce-converter.md](beckn-cce-converter.md) section 7 (audit export) and [sygnal-exchange.md](sygnal-exchange.md) section 6 (Sygnal profile and routing). The CCE Edge box is the two deployables of this set and their database.

| Component | Responsibility | Source |
|---|---|---|
| ONIX | Carries the Beckn methods and exports an audit record of each. Signs, verifies and routes the Sygnal methods: flags from the edge to the counter-party's HMIS and to Case Management, and `on_flag` answers back to the edge | Existing, configured |
| `beckn-cce-converter` | Audit record → hand-off event → the matcher's CloudEvent → posted to the edge | New ([beckn-cce-converter.md](beckn-cce-converter.md)) |
| `cce-edge` intake | Hands each CloudEvent to `MatcherEngine.processInboundEvent` | New controller of about 60 lines, in place of the matcher's Kafka consumer (C-12, C-13) |
| Matcher engine | Dedupes events, matches them to plan steps, enrols the referral, completes steps, creates the next steps with their due dates, schedules SLA rows | Reused unchanged, as a library. The edge adds an index (C-11) and reads its plan extensions beside it (C-5) |
| SLA evaluator | Claims due SLA rows, judges each step `MET`, `OVERDUE` or `MISSED`, records deviations | Reused unchanged, as a library |
| Protocol service | Takes plans on its existing API, checks them as FHIR PlanDefinitions, and stores them as protocol definitions, which the matcher reads | Reused unchanged, as a library |
| Deviation notifier, outbox | Turns `OVERDUE` deviations into Sygnal deviation reports, records them, and sends each to the counter-party. Escalates a deviation to Case Management when its step goes `MISSED`. Sends every message with retry, at the address in the receiver's DeDi registry record (D-24). Sends nothing for a step with no deadline or for a referral whose terminal step is completed (D-10) | New (C-14, C-15). C-15 copies the ONIX client from `cce-beckn-service` and ports it to Jackson 3 |
| `on_flag` receipt | Receives `sygnal/deviation/on_flag`, the counter-party's answer to a flag this edge sent, on a listener of its own, and records the respondent's status | New (C-16) |
| PostgreSQL | One schema: the matcher's tables, the protocol tables and the edge's Sygnal tables | Existing database engine |

## 2. From converter to edge

The converter (`beckn-cce-converter`) posts each event to the edge over HTTP. There is no Kafka (D-5).

| Concern | How it is handled |
|---|---|
| Entry point | `POST /edge/v1/events` (C-13). It calls `MatcherEngine.processInboundEvent`, the method the matcher's Kafka consumer called, so matching and everything after it are unchanged |
| Order of delivery | The converter posts an export's events at the same time while it handles the export (CR-13), so the edge can process a referral's events in any order, and ONIX can export an answer before the request it answers (L-13). Delivery lanes, to keep each referral's order, are recorded for later |
| Duplicates | The matcher's event log refuses a repeated `(id, source)`, as it did for Kafka redeliveries |
| Retry | The converter retries a failed post with back-off (CR-14). This replaces the matcher's Kafka retry |
| Events that cannot be processed | The converter writes them to its dead-letter file, which an operator replays (CR-15). This replaces the `cce.events.inbound.dlq` topic |
| Edge outage | The converter fails ONIX's export, and ONIX retries it. Events survive only as long as ONIX keeps retrying. Accepted for this work (L-1, D-15) |
| Infrastructure | None beyond the two services and PostgreSQL. The edge reads the network's DeDi registry, which ONIX already uses |


## 3. One referral end to end

Facility A (the seeker) refers a patient to facility B (the provider). Both run an installation. The plan is the routine plan of [plan-definition.md](plan-definition.md) section 6.

```mermaid
sequenceDiagram
  autonumber
  participant HA as HMIS A
  participant OA as ONIX A
  participant CA as Converter A
  participant EA as cce-edge A
  participant OB as ONIX B
  participant HB as HMIS B
  HA->>OA: confirm (referral R)
  OA->>OB: confirm
  OA-->>CA: audit record (confirm, SENT, 200)
  CA->>EA: CloudEvent subject=R, action=confirm
  Note over EA: enrol R in the routine plan, complete "placed",<br/>create "received" (+1h), "accepted" (+3d),<br/>"attended" (+17d) and "completed" (+47d), all from placement
  OB-->>OA: on_confirm
  OA-->>CA: audit record (on_confirm, RECEIVED, 200)
  CA->>EA: CloudEvent action=on_confirm
  Note over EA: complete "received" → MET
  Note over EA: 3 days pass with no acceptance
  EA->>EA: SLA evaluator: "accepted" OVERDUE → deviation row
  EA->>OA: sygnal/deviation/flag SLA_BREACH, accepted (Sygnal caller)
  OA->>OB: signed flag
  OB->>HB: sygnal/deviation/flag
  HB-->>OB: ACK
  Note over HB: the HMIS decides what action to take
  HB->>OB: sygnal/deviation/on_flag ACKNOWLEDGED
  OB->>OA: on_flag
  OA->>EA: on_flag
  Note over EA: record respondentStatus
  HB->>OB: on_status BOOKING_CONFIRMED
  OB->>OA: on_status
  OA-->>CA: audit record (on_status, RECEIVED, 200)
  CA->>EA: CloudEvent action=on_status
  Note over EA: complete "accepted" (late),<br/>"attended" stays due at +17d from placement
  EA->>OA: sygnal/deviation/flag reporterStatus CLOSED
  OA->>OB: signed flag
  OB->>HB: flag, same id, CLOSED
```

Had `accepted` still been open one day after its deadline, it would have gone `MISSED`, and edge A would have sent the same deviation to Case Management. The deviation is recorded in A's database. R's answers carry its urgency, so they are recorded in the routine plan only; an answer without one would also be recorded, without deadlines, in A's urgent and emergency plans (D-29, L-16). B's edge is not drawn: it receives R's hand-off events but matches none, because the plans track the seeker's side only (P-9, AT-11).

## 4. The three services in one application

Today the matcher, the SLA service and the protocol service are three deployments over one shared database, and none calls another. They meet only on tables:

- the protocol service writes `protocol_definition`, which the matcher reads on a timer;
- the matcher inserts rows in `step_sla_state_transition`, which the SLA service claims and judges.

The edge runs all three in one Spring Boot application and keeps those tables as the boundaries. Their code is not changed (D-1):

- The four repositories, `cce-common-util` included, are git submodules of `cce-edge` at `release-2.1.0`, built as plain jars through Gradle's `includeBuild`.
- The edge's application class starts the three services' beans, and leaves out their own application classes and the Kafka consumer (C-1, C-12). The SLA evaluator's `@Scheduled` loop runs in the same process as the matcher's protocol cache refresh.
- One Flyway history, from the edge's own migrations: the matcher's, with the protocol tables added, and the edge's tables after them (C-4).
- The deviation notifier keeps the effects of the services' referral behaviour from the counter-party (D-10).

Details are in [cce-edge-service.md](cce-edge-service.md).

## 5. Privacy

Controls for R-27, by layer:

| Layer | Control |
|---|---|
| ONIX | The audit fields file in `selective` mode exports only coordination fields: ids, action, state, urgency, codes ([beckn-cce-converter.md](beckn-cce-converter.md) section 7). If the file is not applied, ONIX exports messages in full to the converter, inside the installation, which is acceptable (D-26). At log level `info`, ONIX's own log holds every request body, patient data included, which is also acceptable: the logs stay in the installation (D-34) |
| Converter | Builds the hand-off event from a fixed list of fields, and never forwards, stores or logs a record body (CR-11) |
| Matcher | `subject` is the referral's contract id, a random UUID issued by the HMIS, not a patient identifier (D-2). `matcher_event_log.data` holds the hand-off event, which carries only allow-listed fields |
| Sygnal messages | A deviation report carries the referral id, participant ids, state codes, severity and an evidence hash (R-27) |

## 6. Technology

| Concern | Choice | Basis |
|---|---|---|
| Language, framework | Java 21, Spring Boot 4.2.x, Jackson 3, Gradle | As the reused services at `release-2.1.0` |
| Database | PostgreSQL 16 | As the reused services |
| Converter | Java 21, Spring Boot, `grpc-java` with the `opentelemetry-proto` stubs for OTLP gRPC | Recommendation. Same stack as the edge, one team |
| Expressions | Apache Johnzon JSON logic 2.0.2, through `FhirExpressionEvaluator`'s `text/jsonlogic` branch | Already used by the matcher |
| HAPI FHIR | Parses the plans, in the protocol service and the matcher. It parses no event | D-3, D-9 |
