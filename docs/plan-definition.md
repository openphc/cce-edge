# Plan definition

## 1. Purpose

A plan says how a referral should move through its stages, and by when. It is written as a FHIR R4 `PlanDefinition`, the format the central CCE uses for its protocols (D-3). Plans are posted to the reused protocol service at the edge (section 7). The matcher reads them with its existing FHIR parser. Neither service is changed. Where the matcher has no field for something the edge needs, a step carries an extension (section 2.3).

There is one plan per urgency, and every step of a plan tests the urgency (D-29). A plan's first step matches only a `confirm` of its urgency, and every deadline counts from that step. The routine plan also takes a `confirm` with no urgency. Every later step matches an answer of the plan's urgency, or an answer with no urgency. So an answer is recorded only in the plan of its referral's urgency. The exception is an answer with no urgency: the matcher enrols a referral in a plan when any step of that plan matches, so such an answer is also recorded in the plans of the other urgencies, without deadlines (L-16).

A plan does three jobs:

| Job | Where in the plan |
|---|---|
| Which message reports which stage | Each step's trigger condition, tested against the hand-off event |
| The order of the stages | Each step's `relatedAction` |
| Deadlines and grace periods | `relatedAction.offsetDuration`, and the `tolerance-days` extension |

## 2. Structure

The schema of the part of FHIR the edge uses is [contracts/schemas/plan-definition.schema.json](contracts/schemas/plan-definition.schema.json).

### 2.1 Plan

| Element | Required | Meaning |
|---|---|---|
| `resourceType` | yes | `PlanDefinition` |
| `url` | yes | The plan's identity, the same for all its versions. Stored in `protocol_definition.url` |
| `version` | yes | A dotted number, such as `1.0.0`. Stored in `protocol_definition.version` |
| `title` | yes | For people |
| `status` | yes | `active` |
| `action[]` | yes | The steps, in the order they are expected |

### 2.2 Step

Each `action` is one step.

| Element | Required | Meaning |
|---|---|---|
| `id` | yes | `^[a-z][a-z0-9_]{0,63}$`. Becomes `step_instance.action_id` |
| `title` | yes | For people |
| `type` | yes | The coding `step` of `http://openphc.org/fhir/CodeSystem/action-type`, which the parser requires |
| `requiredBehavior` | yes | `must`: the step is required. `could`: the step is optional; it is recorded when it happens and never judged |
| `trigger[0]` | yes | `type` `named-event`, no `data`, and a `condition` with `language` `text/jsonlogic`. When the condition is true for an event, that event completes the step (section 3) |
| `relatedAction[0]` | no | The step's deadline: `actionId` of an earlier step, `relationship` `after-end`, and `offsetDuration`. The step is due `offsetDuration` after the named step is completed |
| `extension[]` | no | Section 2.3 |

The **entry step** is the one required step with no `relatedAction`. In the referral plans it is `placed`. A plan has exactly one (P-3). It is where every deadline starts.

### 2.3 Extensions

Each URL starts with `http://openphc.org/fhir/StructureDefinition/`. The protocol service ignores the `cce-edge-` extensions. The matcher ignores them too, but reads `tolerance-days`.

| Extension | Value | Read by | Meaning |
|---|---|---|---|
| `tolerance-days` | `valueInteger`, 1 to 366 | Matcher | The grace period after the due date, in whole days. If the step is still not completed when it ends, the SLA evaluator judges the step `MISSED`, and the edge escalates the deviation to Case Management. Only on a step with a deadline (P-11). A step without it is never judged `MISSED` |
| `cce-edge-state` | `valueCode`, `^[A-Z][A-Z0-9_]{0,63}$` | Edge | The referral state the step reports, such as `ACCEPTED`. Sent as `expectedState` and `observedState` in a deviation report |
| `cce-edge-deviation-type` | `valueCode` `NOT_RECEIVED` or `SLA_BREACH` | Edge | The Sygnal `deviationType` sent when the step's deadline is breached. Required on every step with a deadline, and only there (P-11) |
| `cce-edge-severity` | `valueCode` `LOW`, `MEDIUM` or `HIGH` | Edge | The Sygnal `severity` sent with the deviation. Required on every step with a deadline, and only there (P-11) |
| `cce-edge-terminal` | `valueBoolean` `true` | Edge | The step ends the referral (section 2.4) |

Sygnal allows either `SLA_BREACH` or `NOT_ACCEPTED` for an acceptance that did not come in time. The plans use `SLA_BREACH` for every stage except receipt, which uses `NOT_RECEIVED`: "a hand-off was never received".

### 2.4 Terminal steps

A terminal step is a stage after which nothing more is expected of the referral. In the referral plans these are `completed`, `declined` and `cancelled`.

The marker is needed because of how the matcher works. When a terminal step is completed, the matcher does not end the enrolment: it stays `ACTIVE`, and the referral's open steps keep their deadlines (L-8). For a referral the provider declined, `accepted`, `attended` and `completed` would each pass their deadline and go `OVERDUE`. Without the marker, the edge would send the provider three `SLA_BREACH` flags for a referral it had properly declined.

What the edge does once a terminal step of a referral is completed:

- It sends no new deviation for that referral. Its later `OVERDUE` and `MISSED` rows stay in the `deviation` table, and are counted as `REFERRAL_ENDED` ([sygnal-exchange.md](sygnal-exchange.md) section 2.1).
- It closes every deviation it has open for the referral, and sends the closing flags (section 2.2 of that file).

What the marker does not do:

- It does not end the enrolment, and it does not stop the SLA evaluator from judging the open steps.
- It is not sent anywhere. Sygnal deviations are about single stages; the marker only decides whether a breached stage is still worth reporting.

Rules: the entry step is not terminal (P-3), and no step counts its deadline from a terminal step (P-10). A terminal step may itself have a deadline: in the routine plan, `completed` has one.

### 2.5 Example

The `received` step of the demonstration plan:

```json
{
  "id": "received",
  "title": "Received by the receiving facility",
  "type": { "coding": [ { "system": "http://openphc.org/fhir/CodeSystem/action-type", "code": "step" } ] },
  "requiredBehavior": "must",
  "extension": [
    { "url": "http://openphc.org/fhir/StructureDefinition/cce-edge-deviation-type", "valueCode": "NOT_RECEIVED" },
    { "url": "http://openphc.org/fhir/StructureDefinition/cce-edge-severity", "valueCode": "MEDIUM" },
    { "url": "http://openphc.org/fhir/StructureDefinition/tolerance-days", "valueInteger": 1 }
  ],
  "trigger": [ {
    "type": "named-event",
    "name": "received",
    "condition": {
      "language": "text/jsonlogic",
      "expression": "{\"and\":[{\"==\":[{\"var\":\"event.role\"},\"SEEKER\"]},{\"==\":[{\"var\":\"event.direction\"},\"RECEIVED\"]},{\"==\":[{\"var\":\"event.outcome\"},\"ACK\"]},{\"in\":[{\"var\":\"event.action\"},[\"on_confirm\",\"on_status\",\"on_update\"]]},{\"or\":[{\"==\":[{\"var\":\"event.urgency\"},\"ROUTINE\"]},{\"!\":[{\"var\":\"event.urgency\"}]},false]}]}"
    }
  } ],
  "relatedAction": [ {
    "actionId": "placed",
    "relationship": "after-end",
    "offsetDuration": { "value": 2, "unit": "min", "system": "http://unitsofmeasure.org", "code": "min" }
  } ]
}
```

## 3. Conditions

A step's condition is a JSON logic expression, written as a string in `trigger[0].condition.expression`. The matcher evaluates it with its existing `text/jsonlogic` evaluator (`U/fhir/FhirExpressionEvaluator`, Apache Johnzon). The evaluator wraps the CloudEvent's `data` as `{"event": data}`, so every variable is written `event.<field>`, using the fields of the hand-off event ([beckn-cce-converter.md](beckn-cce-converter.md) section 4).

The expression from the example above, laid out:

```json
{ "and": [
  { "==": [ { "var": "event.role" }, "SEEKER" ] },
  { "==": [ { "var": "event.direction" }, "RECEIVED" ] },
  { "==": [ { "var": "event.outcome" }, "ACK" ] },
  { "in": [ { "var": "event.action" }, [ "on_confirm", "on_status", "on_update" ] ] },
  { "or": [
    { "==": [ { "var": "event.urgency" }, "ROUTINE" ] },
    { "!": [ { "var": "event.urgency" } ] },
    false
  ] }
] }
```

- A `var` for a field the event does not have gives `null`.
- An expression that fails while running counts as `false`. This is how the evaluator already behaves.
- Every condition starts by testing the side of the referral the plan tracks, here `SEEKER` (P-9).
- Every condition of the referral plans ends by testing the urgency, here `ROUTINE` or none (D-29).
- Every `or` ends with `false` (P-8). The matcher's library returns an `or`'s last operand unevaluated when no operand is true, and an unevaluated expression counts as true. A last `false` is returned as itself, so the `or` is false, as JSON logic specifies (D-32).

## 4. Rules

When a plan is stored, the protocol service parses it and runs its existing checks: every action has a unique `id` and the `step` type, every trigger has a condition, every `relatedAction` uses `after-end`, and `tolerance-days` is only on required steps. If a plan fails, it is refused and nothing is stored. The protocol service knows nothing of the `cce-edge-` extensions or of the hand-off event.

The rules below are the edge's own. `contracts/tools/check.py` applies them, and every plan is checked with it before it is posted. The edge does not check them again (L-14).

| Id | Rule |
|---|---|
| P-1 | `resourceType` is `PlanDefinition` and `status` is `active`. `url` and `version` are present. Only one version of a plan is active at a time (section 7) |
| P-2 | Every action is a step, with no nested actions. Step ids are unique and match `^[a-z][a-z0-9_]{0,63}$`. A plan has at least two steps |
| P-3 | Exactly one required step has no `relatedAction`: the entry step. It is not terminal |
| P-4 | A step has at most one `relatedAction`, whose `actionId` names another step of the plan. The links have no loop, and every step that has one can be reached from the entry step by following them |
| P-5 | A step with `relatedAction` is required. The matcher creates a step ahead of its event only when the step is required, so an optional step with a deadline would never be judged |
| P-7 | `offsetDuration` is a whole number of minutes, hours, days or weeks: `unit` and `code` are `min`, `h`, `d` or `wk`. It is between 1 minute and 366 days. The matcher also accepts months and years, but they are refused here because their length varies |
| P-8 | The condition is a JSON object. It uses only the operators `var`, `==`, `!=`, `and`, `or`, `!`, `in` and `if`. Every `var` is `event.` followed by a field of the hand-off event. Every `or` ends with the literal `false` (D-32) |
| P-9 | Every condition is an `and` whose first part is `{"==": [{"var": "event.role"}, <role>]}`, with the same role, `SEEKER` or `PROVIDER`, in every step |
| P-10 | No step's `relatedAction` names a terminal step |
| P-11 | Every step with `relatedAction` has `cce-edge-deviation-type` and `cce-edge-severity`. These two, and `tolerance-days`, appear on no other step |
| P-12 | No two steps of a plan have the same `cce-edge-state` |
| P-13 | The entry conditions of two active plans for the same role should not both match one `confirm`. This cannot be checked in advance. If they do, both plans run deadlines for the referral, and a breach can be sent twice |

## 5. How the edge reads a plan

The matcher parses a plan with `PlanDefinitionParser`, as it does any protocol, and builds its usual records:

| Matcher record and field | From the plan |
|---|---|
| `StepMetadata.id`, `title` | `id`, `title` |
| `StepMetadata.triggers` | One trigger with the step's condition and no data requirements. The matcher evaluates it against every event |
| `StepMetadata.relatedSteps` | The `relatedAction`. The due date is the named step's completion time plus `offsetDuration` (`StepCreationService.addOffset`) |
| `StepMetadata.toleranceDays` | `tolerance-days`. The missed date is the due date plus that many days |
| `StepMetadata.requiredBehavior` | `must` or `could` |

The edge reads its own extensions from the stored plan, `protocol_definition.definition`, the first time it needs them. It keeps them in a cache, `PlanStepExtras`, by protocol definition id and step id (C-5). A stored plan never changes (section 7), so the cache never needs refreshing. The deviation notifier reads the cache (C-14).

## 6. Referral plans

Four plans are in [contracts/examples/plans/](contracts/examples/plans/). The first three are a pilot's plans. The demonstration plan takes the place of the routine plan in a demonstration.

### 6.1 Steps and conditions

All referral plans have the same steps and conditions. They differ only in the urgency their conditions test, deadlines and severities. Every condition starts with the role test for `SEEKER` and ends with the urgency test (D-29). The urgency test of `placed` is in the table. Every other step takes an event of the plan's urgency or one with no urgency; the table gives the rest.

| Step | State | Kind | Completed by |
|---|---|---|---|
| `placed` | `PLACED` | Entry, required | `confirm` sent, outcome `ACK` or `NO_RESPONSE`, with the plan's urgency. The routine plan also takes a `confirm` with no urgency |
| `received` | | Required | Any `on_confirm`, `on_status` or `on_update` received with outcome `ACK`: the provider has shown it holds the referral |
| `accepted` | `ACCEPTED` | Required | `on_status` or `on_update` received, `ACK`, with `lifecycleState` `BOOKING_CONFIRMED`, `ATTENDED`, `NO_SHOW` or `CLOSED`, or `contractStatus` `COMPLETE` |
| `attended` | `ATTENDED` | Required | As above, with `lifecycleState` `ATTENDED` or `CLOSED`, or `contractStatus` `COMPLETE` |
| `completed` | `COMPLETED` | Terminal; required in the routine and urgent plans | As above, with `lifecycleState` `CLOSED` or `contractStatus` `COMPLETE` |
| `no_show` | `NO_SHOW` | Optional | As above, with `lifecycleState` `NO_SHOW` |
| `declined` | `DECLINED` | Optional, terminal | `on_confirm` received, `ACK`, with `lifecycleState` `CANCELLED` or `PROVIDER_CANCELLED`; or `on_status` or `on_update` received, `ACK`, with those states and `reasonCode` `TARGET_REFUSED` or `REFERRAL_REFUSED` |
| `cancelled` | `CANCELLED` | Optional, terminal | `on_status` or `on_update` received, `ACK`, with `lifecycleState` `CANCELLED`, `PROVIDER_CANCELLED`, `WITHDRAWN`, `REVOKED` or `LAPSED`, and not a refusal as above; or `cancel` sent, `ACK` |

The states are those of the `HealthReferral` v2.1 lifecycle (A-2). `on_confirm` means the provider has received the referral, not that it has accepted it.

A later state also completes the earlier stages it implies, at that message's time. So a referral reported attended without an acceptance message raises no false breach of `accepted` (AT-6). A stage reported before an earlier one completes a step that has been open since placement (D-6).

The expected path of a referral through the steps. Each box gives the step id and its state, then its deadline from placement in the routine, urgent and emergency plans (section 6.2). Each arrow names the message or `lifecycleState` that completes the step it points to.

```mermaid
stateDiagram-v2
  direction LR
  [*] --> placed: confirm sent
  placed --> received: on_confirm, on_status or on_update
  received --> accepted: BOOKING_CONFIRMED
  accepted --> attended: ATTENDED
  attended --> completed: CLOSED, or contract COMPLETE
  accepted --> no_show: NO_SHOW
  no_show --> attended: attends later
  received --> declined: provider refuses
  placed --> cancelled: seeker cancels
  received --> cancelled: CANCELLED, WITHDRAWN, REVOKED or LAPSED
  accepted --> cancelled
  completed --> [*]
  declined --> [*]
  cancelled --> [*]
  placed: placed · PLACED
  placed: entry, deadlines start
  received: received
  received: 1 h · 1 h · 15 min
  accepted: accepted · ACCEPTED
  accepted: 3 d · 1 d · 2 h
  attended: attended · ATTENDED
  attended: 17 d · 8 d · 8 h
  completed: completed · COMPLETED
  completed: 47 d · 38 d · none
  no_show: no_show · NO_SHOW
  no_show: no deadline
  declined: declined · DECLINED
  declined: no deadline
  cancelled: cancelled · CANCELLED
  cancelled: no deadline
```

The plans do not enforce this order. A step completes whenever a matching event arrives, and a later state completes the earlier steps too, so a `CLOSED` alone completes `received`, `accepted`, `attended` and `completed`. A terminal step does not end the enrolment: steps still open after it are judged, but no deviation is sent for them (section 2.4, L-8). In the emergency plan, `completed` is optional and has no deadline.

### 6.2 Deadlines, severities and grace

Every deadline counts from `placed`, and all required steps are created when `placed` is completed (D-6).

| Step | Routine | Urgent | Emergency | Demonstration | Deviation type |
|---|---|---|---|---|---|
| `received` | 1 h | 1 h | 15 min, `HIGH` | 2 min | `NOT_RECEIVED` |
| `accepted` | 3 d | 1 d | 2 h, `HIGH` | 5 min | `SLA_BREACH` |
| `attended` | 17 d | 8 d | 8 h, `HIGH` | 15 min | `SLA_BREACH` |
| `completed` | 47 d, `LOW` | 38 d, `LOW` | No deadline: optional and terminal | 25 min, `LOW` | `SLA_BREACH` |

Severity is `MEDIUM` where the table names none. Every step with a deadline has a grace period of 1 day (`tolerance-days` 1), after which it goes `MISSED`.

The routine, urgent and emergency deadlines are the pilot's. The severities and the 1-day grace are proposals, to be confirmed with the pilot. The grace can only be whole days, because that is what the matcher supports (D-16).

### 6.3 What the plans do in less common cases

| Case | Outcome |
|---|---|
| The same state is reported twice | The second report creates and completes another instance of the step. No deadline starts and no deviation is raised (L-9) |
| An answer with no urgency | It completes its step in the referral's plan, as an answer with the urgency does. It also enrols the referral in the plans of the other urgencies and completes its step there. In those plans `placed` is created due at once and goes `OVERDUE`; the edge does not send it (L-16) |
| An answer with an urgency other than its `confirm`'s, for example after the provider re-triaged | It matches only the plan of its own urgency, where it is recorded as in the row above. The referral's own plan does not see it, so that plan's steps stay open and breach (A-2) |
| A state is reported for a referral whose `confirm` the edge never saw | The referral is enrolled in the plan of the report's urgency, or in every plan if the report has none, and tracked there without deadlines (L-2) |
| An answer reaches the edge before the `confirm` it answers | The answer enrols the referral and completes its step, and `placed` is created due at once. The `confirm` then completes `placed`, which creates the other deadlines from placement (L-13) |
| The provider declines at once (`on_confirm` with `CANCELLED`) | `received` and `declined` are completed. The enrolment stays `ACTIVE`, so the `accepted`, `attended` and `completed` deadlines are still judged, but the edge sends no deviation for them (section 2.4, L-8) |
| No-show | `received`, `accepted` and `no_show` are completed, each in a new instance if it was completed before (L-9). `attended` stays open and is judged as usual, so a patient who attends later still completes it |
| The seeker cancels | `cancel` sent and acknowledged completes `cancelled`. As after a decline, the edge sends no deviation for the referral (section 2.4) |
| A `confirm` gets no answer (`NO_RESPONSE`) | The referral is enrolled and every deadline runs. If no provider message arrives in time, a `NOT_RECEIVED` deviation is raised |
| The referral is never accepted | An `SLA_BREACH` deviation is raised at the `accepted` deadline. The `attended` and `completed` deadlines still run from placement, so each raises its own `SLA_BREACH` deviation when it passes. One day after each deadline, the step goes `MISSED` and its deviation is escalated to Case Management |
| The provider's installation sees the same hand-offs | Its events have role `PROVIDER`. No step of a seeker plan matches them, and nothing is enrolled |

## 7. Loading and versions

The protocol service is used as it is (D-19).

- The project team writes the plans and posts the same ones to every edge (D-17). It uses the protocol service's existing endpoint on the edge's local listener: `POST /v1/protocol/protocol-definitions`, with the body `{ "planDefinitionJson": "<the plan, as a JSON string>" }`. The service stores the plan as one `ACTIVE` row of `protocol_definition`. It refuses a plan whose `url` and `version` are already stored.
- The matcher refreshes its cache of plans every `cce.protocol.refresh-interval-ms` (60 seconds), finds the new row and registers its triggers. A posted plan applies to referrals placed after that refresh.
- Each version of a plan is its own row. A new version is posted only when every deadline of the previous one has been judged: when no `step_sla_state_transition` row of its enrolments is still waiting. `protocol_instance.status` cannot show this, because enrolments stay `ACTIVE` (L-8). The previous version is retired first, with `POST /v1/protocol/protocol-definitions/{id}/retire`, and the new one is posted after.
- The order matters for two reasons:
  - Retiring a version drops its triggers. A referral still running on it would stop being tracked, while its open deadlines still went `OVERDUE`.
  - With two versions active, each new referral would run deadlines in both (P-13).
- The protocol service's other endpoints come with it. None is needed.
