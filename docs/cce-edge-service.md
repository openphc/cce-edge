# cce-edge service

## 1. Scope

`cce-edge` is one Spring Boot application that runs `cce-matcher-service`, `cce-step-sla-service` and `cce-protocol-service` as libraries, at `release-2.1.0`, with no change to their code (D-1). It adds (section 3):

- an HTTP intake endpoint in place of the matcher's Kafka consumer;
- the Sygnal exchange: deviations sent to the counter-party and escalated to Case Management, and the counter-party's answers received.

The edge offers no read or operations API (D-25).

## 2. Repository and build

```
cce-edge/
  settings.gradle            includeBuild of the four repositories under libs/
  build.gradle               depends on the three services and cce-common-util
  libs/                      git submodules, pinned at release-2.1.0
    cce-common-util/
    cce-matcher-service/
    cce-step-sla-service/
    cce-protocol-service/
  src/main/java/org/openphc/cce/edge/
                             application class, plan extensions, intake, sygnal
  src/main/resources/
    application.yml          (C-3)
    db/edge/                 the matcher's V1 to V8 with the protocol tables (C-4), then V9__edge.sql
  Dockerfile
```

| Choice | Reason |
|---|---|
| The services as libraries, unchanged | D-1. A fix in a service reaches the edge when the submodules move to the release that carries it |
| Plain jars through `includeBuild` | Each service is a Gradle project with the Spring Boot plug-in, and a build that depends on it gets its plain jar. Each service already includes `cce-common-util` this way, from `../cce-common-util`, so the four sit side by side under `libs/`. Nothing needs publishing |
| Edge code under `org.openphc.cce.edge` | The application class scans `org.openphc.cce`, where the services' beans are |
| The services' tests stay in their repositories | The edge does not change the services' code. The edge's build tests its own (N-6) |


## 3. Edge code

### 3.1 One application

| Id | What | Where | Why | Lines |
|---|---|---|---|---|
| C-1 | `CceEdgeApplication`: `@SpringBootConfiguration`, `@EnableAutoConfiguration`, `@EnableScheduling`, `@EntityScan` of `org.openphc.cce`, and `@ComponentScan` and `@EnableJpaRepositories` of `org.openphc.cce`, both with `nameGenerator = FullyQualifiedAnnotationBeanNameGenerator.class`. The component scan leaves out, by exact class name, `MatcherServiceApplication`, `StepSlaServiceApplication`, `ProtocolServiceApplication`, `M/kafka/consumer/InboundEventConsumer`, `M/config/KafkaConfig` and `U/kafka/IntelligenceTriggerProducer` | `edge/CceEdgeApplication.java` | The scan would otherwise also pick up each service's own application class. By default Spring names a bean after its class's short name, and some short names occur in more than one service: each has an `ObservabilityConfig`, and the matcher and the protocol service both have `ProtocolDefinitionService`, `ProtocolDefinitionRepository` and `TriggerIndexRepository`. Naming beans by full class name avoids the clash | 40 |
| C-3 | `application.yml`: the matcher's keys, the SLA service's `cce.sla.*` keys, the edge's keys (section 4), `spring.flyway.locations: classpath:db/edge`, and Kafka auto-configuration excluded. No `spring.kafka.*` or `cce.kafka.*` keys | resources | Each service's jar has its own `application.yml`, but Spring Boot reads only the first one it finds, which is the edge's. So the edge's file must hold every key | config |
| C-4 | The edge's own migrations in `db/edge`: the matcher's V1 to V8, copied, with the DDL of `protocol_definition`, `action_definition` and `trigger_index` from `cce-protocol-service`'s `V1__initial_schema.sql` added to the top of V1; then `V9__edge.sql` (section 5) | `db/edge/` | The matcher's jar and the protocol service's jar both contain migrations numbered V1 and V2, and Flyway refuses two migrations with the same number. So the edge keeps one set of its own. The protocol tables come first, because the matcher's V1 refers to `protocol_definition`. The edge starts from an empty database. Only SQL is copied, no Java | about 1,300, copied |

### 3.2 Plans

| Id | What | Where | Why | Lines |
|---|---|---|---|---|
| C-5 | `PlanStepExtras`: reads the edge's extensions from a stored plan the first time a step of it is needed, and caches them by protocol definition id and step id ([plan-definition.md](plan-definition.md) section 5) | `edge/plan/` | Plans are FHIR PlanDefinitions (D-3). The matcher has no field for a terminal step, the state, the deviation type or the severity | 120 |

Plans are posted to the protocol service's existing endpoint, which the edge serves on its local listener as the service defines it ([plan-definition.md](plan-definition.md) section 7).

### 3.3 Referral behaviour

The matcher's and the SLA service's referral behaviour is used as it is (D-10, section 6).

| Id | What | Where | Why | Lines |
|---|---|---|---|---|
| C-11 | Unique partial index on `protocol_instance (patient_id, protocol_definition_id) WHERE status = 'ACTIVE'` | `V9__edge.sql` | If two events of a new referral were processed at the same moment, each could create an enrolment, because the table has no unique key. With the index, the second insert fails and its transaction is rolled back; the converter retries the event, which then finds the first enrolment. The converter posts an export's events at the same time (CR-13), so two events of a new referral can race | 3 |

### 3.4 Intake without Kafka

| Id | What | Where | Why | Lines |
|---|---|---|---|---|
| C-12 | **No Kafka.** `InboundEventConsumer` and `KafkaConfig` are left out of the scan, and Kafka auto-configuration is excluded (C-1, C-3). `IntelligenceTriggerProducer` needs a `KafkaTemplate`, so it is left out too, and the application class declares in its place `NoKafkaIntelligenceTriggerProducer`, a subclass that passes no `KafkaTemplate` and overrides `publishAndConfirm` to log a warning and return `false` | `edge/` | No broker at the edge (D-5). These are the only classes that use Kafka. Other code still calls the producer (`IntelligenceActionEvaluator`, from the matcher and from the SLA service), but the referral plans declare no intelligence actions, so there is never anything to publish. The Kafka libraries stay on the classpath, because `cce-common-util` depends on them | 25 |
| C-13 | `EventIntakeController`, `POST /edge/v1/events` (section 7). It does what `InboundEventConsumer` did: `facilityService.upsertFacility(event)` and then `matcherEngine.processInboundEvent(event)` | `edge/intake/` | The matcher's entry point without Kafka | 60 |

### 3.5 Sygnal exchange

| Id | What | Where | Lines |
|---|---|---|---|
| C-14 | Deviation notifier, and the column `deviation.reported_at`. Sends a flag to the counter-party for each `OVERDUE` step, escalates the deviation to Case Management when the step goes `MISSED`, and closes deviations. Sends nothing for a step with no deadline, or for a referral whose terminal step is completed | `edge/sygnal/`, `V9__edge.sql` | 260 |
| C-15 | Sygnal outbox and sender. `OnixClient`, `AdapterResult`, the `onixRestClient` part of `ClientsConfig`, `MessageFactory.ack` and `nack`, and the helpers `Json`, `Ids` and `Errors` are copied from `cce-beckn-service`. That service is on Spring Boot 3.4 and Jackson 2, so the copies are ported: the package changes, and their Jackson imports move from `com.fasterxml.jackson` to Jackson 3's `tools.jackson`. A DeDi lookup client with a cache addresses each flag (D-24) | `edge/sygnal/`, `edge/onix/` | 320 new, 350 copied |
| C-16 | Sygnal listener on a second port, which handles each message by its `context.action`, whatever the path (D-20), and the `on_flag` handler. It receives no flag: flags go to the HMIS (D-23) | `edge/sygnal/` | 100 |

[sygnal-exchange.md](sygnal-exchange.md) specifies C-14 to C-16.

### 3.6 Totals

| | Lines |
|---|---|
| Reused unchanged, as libraries (matcher, SLA service, protocol service, `cce-common-util`) | about 9,400 |
| SQL copied from the matcher's and the protocol service's migrations (C-4) | about 1,300 |
| Copied from `cce-beckn-service` and ported (C-15) | about 350 |
| New in `cce-edge` (C-1, C-5, C-11 to C-16) | about 950 |
| New, `beckn-cce-converter` | about 800 |

## 4. Configuration

The matcher's and SLA service's existing keys keep their meaning and defaults. The edge adds the `cce.edge.*` keys.

| Key | Default | Meaning |
|---|---|---|
| `server.port` | `8090` | Local listener: intake, the protocol service's API, actuator |
| `cce.edge.sygnal.port` | `8081` | Sygnal listener for `on_flag`, for the installation's ONIX only (C-16) |
| `cce.edge.intake.apiKey` | required | Key the converter sends on `POST /edge/v1/events` |
| `cce.edge.network.id` | required | `networkId` of the Sygnal messages the edge sends |
| `cce.edge.participantId` | required | The served facility's subscriber id. One per installation (D-31) |
| `cce.edge.onixCallerUrl` | required | The Sygnal caller module of the installation's ONIX |
| `cce.edge.caseManagement.participantId` | required | Where `MISSED` deviations are escalated (C-14). In this work it is a dummy participant |
| `cce.edge.registry.url` | required | The network's DeDi registry, the one ONIX's `dediregistry` plug-in uses. Counter-parties are looked up in it (D-24) |
| `cce.edge.registry.timeout`, `cce.edge.registry.cacheTtl` | `PT5S`, `PT1H` | Registry lookups by the outbox sender (C-15) |
| `cce.edge.notifier.interval` | `PT15S` | How often the deviation notifier runs (C-14) |
| `cce.edge.outbox.interval`, `cce.edge.outbox.maxAttempts`, `cce.edge.outbox.maxBackoff` | `PT5S`, `20`, `PT1H` | Outbox sender (C-15) |
| `cce.edge.onix.callTimeout` | `PT10S` | Wait for an answer from ONIX's Sygnal caller |
| `spring.datasource.hikari.connection-timeout` | `3000` | Milliseconds to wait for a database connection. Below the converter's `edge.timeout` (`PT5S`), so that a database outage is answered `503` and the converter retries and dead-letters the event (CR-14), instead of timing out (AT-10) |
| `cce.sla.poll-interval-ms`, `cce.sla.batch-size`, `cce.sla.max-backoff-seconds` | `5000`, `100`, `3600` | As in the SLA service |
| `spring.flyway.locations` | `classpath:db/edge` | The edge's own migrations (C-4) |
| `spring.flyway.mixed`, `spring.flyway.postgresql.transactional-lock` | `true`, `false` | V5 runs `CREATE INDEX CONCURRENTLY`, which PostgreSQL refuses inside a transaction and which waits for every open transaction to end. `mixed` runs V5 outside a transaction, as the matcher does. Flyway's transactional lock holds a transaction open for the whole run, so with it V5 waits forever (C-4) |
| `cce.protocol.refresh-interval-ms` | `60000` | As in the matcher. Also how soon a posted plan applies ([plan-definition.md](plan-definition.md) section 7) |

## 5. Database

One PostgreSQL schema, created by Flyway from the edge's own migrations (C-4).

| Table | Origin | Use at the edge |
|---|---|---|
| `protocol_definition` | `cce-protocol-service` DDL (C-4) | One row per plan version, written by the protocol service (D-19) |
| `action_definition`, `trigger_index` | `cce-protocol-service` DDL (C-4) | Empty: plans have no intelligence actions, and their triggers are condition-only. Kept because the protocol service maps them |
| `matcher_event_log` | Matcher DDL (C-4) | One row per hand-off event; `data` holds the hand-off event. The dedupe key |
| `protocol_instance` | Matcher DDL (C-4) | One row per referral per plan. `patient_id` holds the referral id (D-2) |
| `step_instance` | Matcher DDL (C-4) | One row per stage of a referral: status, `sla_status`, `due_date`, `completed_at`, `matched_event_id` |
| `step_sla_state_transition` | Matcher DDL (C-4) | The deadlines the SLA evaluator judges: `DUE_DATE_REACHED`, `MISSED_DATE_REACHED` (the end of the grace period) and `MET_CONDITION_REACHED` |
| `deviation` | Matcher DDL (C-4) | `OVERDUE`, `MISSED` and `ORDER_VIOLATION`. Gains `reported_at` (C-14) |
| `protocol_instance_history`, `step_instance_history` | Matcher DDL (C-4) | Status history |
| `step_group_instance`, `facility`, `intelligence_event_log` | Matcher DDL (C-4) | Unused by the referral plans |
| `sygnal_deviation` | New (V9) | Each Sygnal deviation the edge has raised ([sygnal-exchange.md](sygnal-exchange.md) section 4) |
| `sygnal_outbox` | New (V9) | Flags waiting to be sent |

`V9__edge.sql` holds:

- the C-11 index;
- `ALTER TABLE deviation ADD COLUMN reported_at TIMESTAMPTZ`;
- the two new tables;
- a trigger on `step_instance` that keeps a step's completion when a stale write would undo it (D-33).

## 6. How a referral is tracked

This is the matcher's and SLA service's existing behaviour, described for a referral. The edge's part is the report in step 7.

1. **Event.** A CloudEvent arrives on `POST /edge/v1/events`. `matcher_event_log` refuses a repeat of `(id, source)`, and the repeat is counted as a duplicate.
2. **Match.** `ResourceTypeDetector` returns `null` for the hand-off event, so the FHIR structural tier finds nothing. Every condition-only trigger, that is every step of every active plan, is evaluated against `{"event": data}` with JSON logic. Each true condition is a match: (plan, step).
3. **Enrol.** For each match, the referral (`subject`) is enrolled in the plan, or its existing enrolment is used. Any step enrols, not only the entry step. Every step tests the urgency, but the steps after `placed` also take an event with no urgency, so such an answer, or `cancel`, also enrols the referral in the plans of the other urgencies (D-29, L-16).
4. **Complete.** The step's open instance is completed at the event's `time` (`observedAt`). If it has none, the matcher creates one due at that time and completes it, also when the step was completed before (L-9). For a required step, the matcher schedules a `MET_CONDITION_REACHED` row when the completion is on time.
5. **Follow-on.** `ProgressiveInstantiationService` creates the required steps whose `relatedAction` names this step, due `offset` after this completion, unless the step already has an instance. In the referral plans every required step names `placed`, so all are created when the referral is placed (D-6). `StepSlaScheduleService` schedules their `DUE_DATE_REACHED` rows. `OrderViolationDetector` records an `ORDER_VIOLATION` when a step completes while a required step its `relatedAction` names is open. `MandatoryStepBackfillService` creates missing earlier required steps, due at once: in the referral plans that is `placed`, when a report is matched in an enrolment that `confirm` did not start.
6. **Judge.** Every `cce.sla.poll-interval-ms`, the SLA evaluator claims due rows (`FOR UPDATE SKIP LOCKED`) and judges each step:
   - `MET`: completed by its due date;
   - `OVERDUE`: not completed by its due date;
   - `MISSED`: still not completed when the grace period after the due date (`tolerance-days`) ran out.

   `OVERDUE` and `MISSED` each write a `deviation` row. A completed terminal step does not end the enrolment, so the open steps of a declined or cancelled referral are judged too (L-8).
7. **Report.** The deviation notifier turns each new `OVERDUE` row into a Sygnal deviation, records it and sends it to the counter-party. For a `MISSED` row it escalates that deviation to Case Management (C-14, [sygnal-exchange.md](sygnal-exchange.md) section 2). It skips a step with no deadline in the plan, which is a `placed` step created by backfill, and every step of a referral whose terminal step is completed. Those rows stay in the `deviation` table.

Every step runs in the matcher's one transaction per event, as today. An exception rolls back the event log row, so a redelivery or retry is safe.

The SLA evaluator does not wait for the matcher to catch up (L-5).

## 7. Intake endpoint

`POST /edge/v1/events`, on the local listener.

| | |
|---|---|
| Authentication | Header `X-API-Key` equal to `cce.edge.intake.apiKey`; otherwise `401` |
| Body | One `CloudEventMessage` as JSON ([beckn-cce-converter.md](beckn-cce-converter.md) section 5). `Content-Type` `application/cloudevents+json` or `application/json` |
| Checks | `Content-Type` one of the two above; the body is JSON; `specversion` `1.0`; `id`, `source`, `subject` and `time` present, and `time` a date; `data` an object with `schema` `cce-edge/handoff-event/1`. Otherwise `400` with `{ "error": { "code": "INVALID_EVENT", "message": "<field>" } }`, where `<field>` is `Content-Type`, `body` or the property's name. The answer never repeats the request's content |
| Processing | `facilityService.upsertFacility(event)`, then `matcherEngine.processInboundEvent(event)`, in the calling thread. The converter posts an export's events at the same time (CR-13), so several events are processed at once. Each event is processed in its own transaction |
| `202` | Processed, matched or not, or a duplicate |
| `503` | Processing threw. The transaction was rolled back, and the converter retries |

## 8. Build order

| Step | Outcome | Shown by |
|---|---|---|
| 0. ONIX trial | Two ONIX v1.9.4 instances, each with the four modules of D-22 and a stub service behind it. A flag crosses to the stub behind the receiver's flag route, and its `on_flag`, carrying the flag's `messageId`, crosses back to the stub behind the `on_flag` route. A message whose `context.senderId` is not the signer is refused (A-7). A facility's record is found in the registry by subscriber id alone (A-8). The audit export carries the Sygnal traffic as well, and the converter's filter would skip it (CR-6). No edge code is needed | A short report. A failure is settled before step 1 |
| 1. One application | C-1, C-3, C-4 and C-12. The four repositories resolve as plain jars through `includeBuild`; the application starts with the three services' beans, reads its own `application.yml`, needs no broker, and builds its schema from `db/edge` | A start against an empty PostgreSQL |
| 2. Audit route | ONIX exports to the converter; the gate checks of [beckn-cce-converter.md](beckn-cce-converter.md) section 7 hold; the converter posts to the edge; C-13 | AT-9 |
| 3. Referral tracking | C-5 and C-11; the plans of [plan-definition.md](plan-definition.md) section 6, posted through the protocol service | AT-1 to AT-7, AT-12 |
| 4. Sygnal exchange | C-14 to C-16; ONIX Sygnal profile and routing ([sygnal-exchange.md](sygnal-exchange.md) section 6); the centre's dummy participant | AT-2 to AT-5, AT-10, AT-14, AT-15 |
| 5. Demonstration | The demonstration plan | AT-1 to AT-15, end to end |

Step 3 checks only the tracking part of AT-2 to AT-5: verdicts, due dates, enrolments and `deviation` rows. Their Sygnal checks run in step 4.

## 9. Observability

The matcher's and SLA service's metrics are kept: events processed, matched, zero-match and duplicate; matching time; SLA transitions applied and skipped; batches failed; transitions due. Added:

| Metric | Meaning |
|---|---|
| `cce_edge_deviations_reported_total{type,severity}` | C-14 |
| `cce_edge_deviations_escalated_total` | C-14 |
| `cce_edge_deviations_withheld_total{reason}` | C-14: `NO_DEADLINE` or `REFERRAL_ENDED` |
| `cce_edge_outbox_pending`, `cce_edge_outbox_failed_total{reason}` | C-15 |
| `cce_edge_registry_lookups_total{result}` | C-15 |
| `cce_edge_on_flag_received_total{result}` | C-16 |

Logs carry referral ids, step ids and event ids.
