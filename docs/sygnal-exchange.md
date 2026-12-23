# Sygnal exchange

This file describes the Sygnal messages `cce-edge` sends and receives:

- how a deadline breach becomes a Sygnal deviation, sent to the counter-party;
- how a deviation that stays open past its grace period is escalated to Case Management;
- how the edge records the counter-party's answer.

The message shapes are those of the Sygnal OpenAPI document v0.9, kept in [`contracts/sygnal/sygnal-coordination-apis.yaml`](contracts/sygnal/sygnal-coordination-apis.yaml).

## 1. What is exchanged

Sygnal's counter-party principle: the party that waits runs the timer, and when a deadline passes it flags the party it is waiting for. In a referral the seeker waits, so the seeker's edge raises deviations (D-8). At the flagged facility, the HMIS receives the flag and answers it. The edge there takes no part (D-23).

| Message | From → to | When |
|---|---|---|
| `sygnal/deviation/flag`, `reporterStatus: OPEN` | Seeker's edge → provider's HMIS | A step goes `OVERDUE` in a referral that has not ended |
| `sygnal/deviation/flag`, same report | Seeker's edge → Case Management | The same step goes `MISSED`: its grace period has also passed, and the deviation is still open |
| `sygnal/deviation/flag`, same `id`, `reporterStatus: CLOSED` | Seeker's edge → provider's HMIS, and Case Management if it was escalated | The flagged step is completed late, or the referral ends |
| `sygnal/deviation/on_flag`, with `respondentStatus` | Provider's HMIS → seeker's edge | The provider's HMIS answers a flag |

Every Sygnal message goes through two ONIX instances. The sender's ONIX signs it in its Sygnal caller module. The receiver's ONIX verifies it in its Sygnal receiver module, and routes it by action (section 6).

In this work, Case Management is a dummy participant, called the centre (section 3.3).

## 2. Raising a deviation (deviation notifier, C-14)

The matcher's SLA evaluator judges each step with a deadline, and writes a `deviation` row for each breach:

- `OVERDUE`: the step was not completed by its due date;
- `MISSED`: it was still not completed when its grace period, `tolerance-days` after the due date, ran out (D-16).

The deviation notifier turns these rows into Sygnal messages. It runs every `cce.edge.notifier.interval`, in two passes. Each row is handled in its own transaction.

### 2.1 Pass 1: new rows

The notifier claims `deviation` rows with `reported_at IS NULL`, oldest `detected_at` first, `FOR UPDATE SKIP LOCKED`, at most 100. It handles each row by the first line of this table that fits, and then sets `reported_at`.

| Row | What the notifier does |
|---|---|
| `ORDER_VIOLATION` | Nothing more. Order violations are recorded, not sent (D-13) |
| `OVERDUE` or `MISSED` on a step without a deadline in the plan | Nothing more; counted as `NO_DEADLINE`. Such a step has no `cce-edge-deviation-type` (P-11). In the referral plans it is only `placed`, when the matcher created it for a referral whose `confirm` it had not seen (L-2, L-13, L-16) |
| `OVERDUE` or `MISSED` in a referral that has ended: one of its terminal steps (`cce-edge-terminal`) is completed | Nothing more; counted as `REFERRAL_ENDED` (L-8) |
| `OVERDUE` | Creates a `sygnal_deviation`: a new UUID, `reporterStatus` `OPEN`, and the plan step's `deviationType` and `severity`. Queues a flag to the counter-party |
| `MISSED`, and the step's `sygnal_deviation` is still `OPEN` | Sets the deviation's `escalated_at`. Queues the same report, with the same `id`, to Case Management (`cce.edge.caseManagement.participantId`) |
| `MISSED`, otherwise | Nothing more. The deviation was already closed, or none was raised |

A deviation is escalated even when its flag to the counter-party failed. Case Management then still learns of it.

### 2.2 Pass 2: closing

For each `sygnal_deviation` with `reporterStatus` `OPEN`, the notifier checks whether its step is now `COMPLETED`, or whether its referral has ended. If so, it sets `reporterStatus` to `CLOSED`, and queues the report again with the same `id`:

- to the counter-party, unless the first flag to the counter-party failed;
- to Case Management, if the deviation was escalated and that flag did not fail.

The outbox sends a closing flag only after the earlier flag to the same receiver (section 5).

### 2.3 The values of a raised deviation

The notifier reads them from the tables the matcher fills:

| Value | Source |
|---|---|
| Referral id | `protocol_instance.patient_id` |
| Served participant, counter-party's Beckn id, `transactionId` | The hand-off event that first completed the entry step (`placed`): `step_instance.matched_event_id` → `matcher_event_log.data` (`participantId`, `providerId`, `transactionId`) |
| Counter-party's Sygnal id | Its Beckn subscriber id, `providerId` (D-24) |
| Receiver's address | Its record in the network's DeDi registry, read when the flag is sent (section 5) |
| `expectedState` | The `cce-edge-state` of the breached step. Left out when the step has none, as for `received` |
| `observedState` | The `cce-edge-state` of the furthest step, in plan order, that has a state and a completed instance, such as `PLACED` |
| `evidenceHash` | The `evidenceHash` of the hand-off event that first completed that step, when it has one |
| `deviationType`, `severity` | The breached step's `cce-edge-deviation-type` and `cce-edge-severity` |

### 2.4 Flag message

```json
{
  "context": {
    "version": "2.0.0",
    "action": "sygnal/deviation/flag",
    "networkId": "<cce.edge.network.id>",
    "senderId": "<served participant>",
    "receiverId": "<counter-party, or Case Management>",
    "receiverUri": "<url of the receiver's DeDi record>",
    "transactionId": "<the referral's Beckn transactionId>",
    "messageId": "<new UUID per queued flag>",
    "timestamp": "<when queued>"
  },
  "message": {
    "@context": "https://spec.sygnal.network/contexts/v0.9.jsonld",
    "@type": "sygnal:DeviationReport",
    "id": "<sygnal_deviation.id>",
    "mode": "COUNTER_PARTY",
    "deviationType": "SLA_BREACH",
    "transitionRef": "<referral id>",
    "reportedBy": { "id": "<served participant>", "role": "SEEKER" },
    "against": { "id": "<counter-party>", "role": "PROVIDER" },
    "expectedState": { "@context": "https://raw.githubusercontent.com/Medtronic-LABS/sygnal/main/codedvalues/context.jsonld", "@type": "sygnal:TransitionState", "code": "ACCEPTED" },
    "observedState": { "@context": "https://raw.githubusercontent.com/Medtronic-LABS/sygnal/main/codedvalues/context.jsonld", "@type": "sygnal:TransitionState", "code": "PLACED" },
    "evidenceHash": { "algorithm": "SHA-256", "value": "<hex>" },
    "severity": "MEDIUM",
    "reporterStatus": "OPEN",
    "reportedAt": "<detected_at of the OVERDUE deviation row>"
  }
}
```

The full example is [contracts/examples/deviation-flag--accepted-overdue.json](contracts/examples/deviation-flag--accepted-overdue.json). The report has no `deviationAttributes`. The flag to Case Management carries the same report; only `receiverId`, `receiverUri` and `messageId` differ. A closing flag reuses the report's `id` (D-12).

## 3. Receiving

The edge's Sygnal listener, on port `cce.edge.sygnal.port`, takes one message: `sygnal/deviation/on_flag` (C-16). It takes a `POST` at any path, and handles the message by its `context.action` (D-20). Before a message arrives, ONIX has already checked its signature and checked it against the Sygnal schema. Any other action is refused with `400` NACK `INVALID_CONTEXT`.

A refusal always uses a `4xx` status, never a `2xx` with a NACK body, so that the sender's ONIX records it as refused.

### 3.1 `sygnal/deviation/on_flag` (C-16)

| Step | Rule | If it fails |
|---|---|---|
| 1 | `context.receiverId` is the served participant | `400` NACK `INVALID_CONTEXT` |
| 2 | `message.id` names a `sygnal_deviation` of that participant | `400` NACK `UNKNOWN_DEVIATION` |
| 3 | `context.senderId` is that deviation's counter-party | `400` NACK `PARTY_MISMATCH` |
| 4 | Store `respondentStatus` and the time, and answer `200` ACK | |

The edge does not check that `respondentStatus` is present: Sygnal says an `on_flag` carries it, and ONIX checks the message against the Sygnal schema before it arrives. The answer changes nothing else: not the referral, and not the deviation's `reporterStatus`. Sygnal does not yet say what an answer should change, or how long a reporter should wait for one (O-11, O-12). If no answer comes, the deviation simply has no respondent's status.

### 3.2 At the counter-party: what its HMIS does

The HMIS's handling of a flag is outside this build. The HMIS adaptors are built to do the following, and the demonstration's HMIS stubs do it ([requirements.md](requirements.md) section 3):

- Answer the flag with `200` ACK, or refuse it with a `4xx` NACK.
- Treat a flag whose `id` it already holds as an update of that deviation, such as its closing (D-12).
- Decide what to do about the deviation, and set `respondentStatus` to `ACKNOWLEDGED`, `RESOLVED` or `DISPUTED`.
- Answer with `sygnal/deviation/on_flag` through its ONIX's Sygnal caller. The answer carries the received report with `respondentStatus` set. Its `context` swaps `senderId` and `receiverId`, sets `receiverUri` to the `url` of the reporter's DeDi record, and repeats the `messageId` and `transactionId` of the flag it answers, because Sygnal pairs an `on_flag` with its flag by `messageId`. Example: [contracts/examples/deviation-on-flag--acknowledged.json](contracts/examples/deviation-on-flag--acknowledged.json).

### 3.3 At the centre: the dummy participant

The central system is not built in this work (D-7). A dummy participant stands in for Case Management. It is registered in the network's DeDi registry like a facility, and its subscriber id is set as `cce.edge.caseManagement.participantId`. The demonstration runs it as a stub behind its own ONIX, which has a Sygnal receiver module. The stub takes each escalated flag, answers `200` ACK and records it. It sends no `on_flag`.

## 4. Tables

**`sygnal_deviation`**

| Column | Type | Meaning |
|---|---|---|
| `id` | UUID, PK | The report's `id` |
| `participant_id`, `counterparty_id` | text | The served participant that raised it, and the counter-party it was raised against |
| `referral_id` | text | `transitionRef` |
| `step_instance_id` | UUID | The breached step. Unique |
| `deviation_type`, `severity`, `expected_state`, `observed_state` | text | As sent |
| `reporter_status` | `OPEN` \| `CLOSED` | |
| `respondent_status` | `ACKNOWLEDGED` \| `RESOLVED` \| `DISPUTED`, null | From the counter-party's `on_flag` |
| `escalated_at` | timestamptz, null | When the deviation was sent to Case Management |
| `report` | JSONB | The last report sent, without the envelope |
| `created_at`, `updated_at`, `respondent_status_at` | timestamptz | |

**`sygnal_outbox`**

| Column | Type | Meaning |
|---|---|---|
| `id` | UUID, PK | |
| `sygnal_deviation_id` | UUID, FK | The deviation the flag belongs to |
| `participant_id` | text | The served participant whose ONIX caller sends it |
| `receiver_id` | text | The counter-party, or Case Management |
| `payload` | JSONB | The `sygnal/deviation/flag` message, built when queued. The sender sets `context.receiverUri` (section 5) |
| `status` | `PENDING` \| `SENT` \| `FAILED` | |
| `failure_reason` | `NOT_REGISTERED` \| `REFUSED` \| `GAVE_UP`, null | Why a `FAILED` row failed |
| `attempts`, `next_attempt_at`, `last_status_code`, `created_at`, `sent_at` | | |

## 5. Outbox sender (C-15)

Every `cce.edge.outbox.interval`, the sender claims `PENDING` rows that are due, `FOR UPDATE SKIP LOCKED`, one at a time, each in its own transaction, and at most 100 a run. It takes only the oldest pending row of each deviation and receiver, so that a closing flag never overtakes the flag it closes, even while that flag waits for a retry. A row stays locked while it is sent, so another edge on the same database skips it (N-5). For each row:

1. **Address.** The sender reads the network's registry, `<cce.edge.registry.url>/query/<cce.edge.network.id>`, and takes the record whose `details.subscriber_id` is the receiver's subscriber id, `receiver_id` (D-24, D-36). It sets `context.receiverUri` in the row's `payload` to the record's `details.url`. The registry's answer is cached for `cce.edge.registry.cacheTtl`.
2. **Send.** It posts the flag with `OnixClient.post(action, payload)`, copied from `cce-beckn-service`, to the participant's `onixCallerUrl`.

```mermaid
flowchart TB
  ROW["sygnal_outbox row, PENDING and due:<br/>the oldest pending row of its deviation and receiver,<br/>so a closing flag never overtakes its open flag"]
  REG["Network's registry: query/&lt;network.id&gt;<br/>record whose details.subscriber_id is receiver_id<br/>answer cached for registry.cacheTtl"]
  POST["POST to the installation's ONIX Sygnal caller<br/>context.receiverUri = the record's details.url"]
  NR["FAILED, NOT_REGISTERED<br/>nothing sent"]
  SENT["SENT"]
  REF["FAILED, REFUSED"]
  MAX{"outbox.maxAttempts<br/>reached?"}
  GU["FAILED, GAVE_UP"]
  WAIT["wait min(outbox.maxBackoff, 2^attempts s)<br/>keep the same messageId"]
  ROW --> REG
  REG -->|"no record, or none live with a url"| NR
  REG -->|"found"| POST
  REG -->|"unreachable, timeout, error status,<br/>or no data.records"| MAX
  POST -->|"success"| SENT
  POST -->|"4xx other than 408 or 429,<br/>or 2xx carrying a NACK"| REF
  POST -->|"408, 429, 5xx, or no answer"| MAX
  MAX -->|"yes"| GU
  MAX -->|"no"| WAIT
  WAIT -->|"retry"| ROW
```

A `FAILED` row is final. The defaults are 1 hour for `registry.cacheTtl` and `outbox.maxBackoff`, and 20 for `outbox.maxAttempts` (cce-edge-service.md section 4).

| Result | Outcome |
|---|---|
| Registry: no record for the receiver, or none `live` with a `url` | `FAILED`, reason `NOT_REGISTERED`. Nothing is sent |
| Registry: unreachable, timeout, an error status, or an answer without `data.records` | Retry |
| ONIX: `OnixResult.isSuccess` | `SENT` |
| ONIX: `isPermanentRefusal`: a `4xx` other than `408` or `429`, or a `2xx` carrying a NACK | `FAILED`, reason `REFUSED` |
| ONIX: anything else: `408`, `429`, `5xx`, unreachable | Retry |

A retry waits `min(cce.edge.outbox.maxBackoff, 2^attempts seconds)`, where `attempts` counts the attempts made, this one included: 2 seconds after the first. After `cce.edge.outbox.maxAttempts` attempts the row is `FAILED`, reason `GAVE_UP`. Every `FAILED` row is counted in `cce_edge_outbox_failed_total{reason}`. A row keeps its `messageId` across retries.

## 6. ONIX configuration

Every installation that takes part, and the centre, needs the following in its ONIX.

**Profile.** The Sygnal modules load the pinned Sygnal v0.9 document. It defines `sygnal/deviation/flag` and `on_flag`. It replaces `cce-sygnal-apis.yaml`, which defines neither (D-18). Every ONIX of the network loads the same version. The Beckn modules keep their `HealthReferral` profile.

**Receiver routing**, in the Sygnal receiver module. A flag goes to the HMIS (D-23), an `on_flag` to the edge:

```yaml
routingRules:
  - version: "2.0.0"
    targetType: "url"
    target:
      url: "http://hmis-sygnal:8080"   # the HMIS adaptor's Sygnal endpoint
    endpoints:
      - sygnal/deviation/flag
  - version: "2.0.0"
    targetType: "url"
    target:
      url: "http://cce-edge:8081"      # cce.edge.sygnal.port; any path is accepted
    endpoints:
      - sygnal/deviation/on_flag
```

At the centre, the receiver module routes `sygnal/deviation/flag` to the stub.

**Registry.** Each facility, and the centre, has one subscriber id for its Beckn and its Sygnal modules (D-24). Its DeDi record's `url` is the address of its Sygnal receiver module, such as `https://onix.facility-b.example.org/sygnal/receiver`. The record is in the network's registry, `cce.edge.network.id`, which holds one record per member. The edge reads it by a DeDi `query` of that registry, since a `lookup` needs the record's key id (D-36). ONIX's `dediregistry` plug-in looks it up by key id to check signatures.

**Caller routing**, in the Sygnal caller module. The edge sends its flags through it, and the HMIS sends its `on_flag` answers:

```yaml
routingRules:
  - version: "2.0.0"
    targetType: "receiver"             # delivered to context.receiverUri
    endpoints:
      - sygnal/deviation/flag
      - sygnal/deviation/on_flag
```

Only ONIX can reach `cce.edge.sygnal.port` (N-8). The edge does not check signatures itself (L-11).

**Checked before the build.** Step 0 of the build order ([cce-edge-service.md](cce-edge-service.md) section 8) tries this configuration on two ONIX instances (A-7, A-8).
