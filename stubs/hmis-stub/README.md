# hmis-stub

Stands in for a facility's HMIS in the demonstration ([requirements.md](../../docs/requirements.md) section 3). It is not a deliverable. One stub runs per facility, behind that facility's ONIX:

- It sends the scripted HealthReferral v2.1 traffic of the acceptance scenarios through its ONIX's callers. ONIX signs each message and sends it on.
- It records and acknowledges the Beckn messages its ONIX routes to it.
- It takes the flags raised against its facility. The first flag of a deviation is answered with `on_flag` `ACKNOWLEDGED`, as [sygnal-exchange.md](../../docs/sygnal-exchange.md) section 3.2 describes.

In the demonstration, A is the seeker and B the provider. Scenarios run on A's stub. A's stub sends A's messages, and asks B's stub to send B's, so each message goes out through, and is signed by, the facility that sends it.

## Build

Needs JDK 21. Gradle comes with the wrapper.

```
cd stubs/hmis-stub
./gradlew build
./gradlew bootJar
docker build -t hmis-stub .
```

## Configure

From the environment. A variable names a key in capitals, with `_` for `.`.

| Key | Environment | What |
|---|---|---|
| `stub.participantId` | `STUB_PARTICIPANTID` | This facility's subscriber id. Required |
| `stub.onixUrl` | `STUB_ONIXURL` | This facility's ONIX, as the stub reaches it; its callers are under it. Required |
| `stub.publicOnixUrl` | `STUB_PUBLICONIXURL` | This facility's ONIX, as the network reaches it: `bapUri` is this URL with `/bap/receiver`. Required |
| `stub.counterParty.id` | `STUB_COUNTERPARTY_ID` | The other facility's subscriber id. Required |
| `stub.counterParty.publicOnixUrl` | `STUB_COUNTERPARTY_PUBLICONIXURL` | The other facility's ONIX, as the network reaches it. Required |
| `stub.counterParty.stubUrl` | `STUB_COUNTERPARTY_STUBURL` | The other facility's stub. Set on A's stub, so that scenarios can run B's side |
| `stub.urgency` | `STUB_URGENCY` | `clinicalUrgencyTier` of a new referral; default `ROUTINE`, the demonstration plan's |
| `stub.becknNetworkId` | `STUB_BECKNNETWORKID` | The Beckn `networkId`, if the network uses one |
| `stub.patient.enabled` | `STUB_PATIENT_ENABLED` | AT-9 (a): every message carries a patient name and identifier outside the audit fields file. Default `false` |
| `stub.patient.name`, `stub.patient.identifier` | `STUB_PATIENT_NAME`, `STUB_PATIENT_IDENTIFIER` | The strings the privacy check searches for; defaults `Zarina Qwertyson` and `MRN-7Q4X-0099` |
| `stub.timeout` | `STUB_TIMEOUT` | How long to wait for ONIX or the other stub; default `PT10S` |

Its ONIX's receiver routing points at the stub: the Beckn receiver at `<stub>/beckn` (the router adds `/<action>`), and the Sygnal receiver's `sygnal/deviation/flag` route at `<stub>` (the router adds `/sygnal/deviation/flag`).

## API

| Request | What |
|---|---|
| `GET /scenarios` | The scenarios and their steps |
| `POST /scenarios/{id}` | Starts a scenario; answers `202` with the referral and when each step is due. A new referral takes `?urgency=`; a continuing scenario needs `?referral=<coordinationId>` |
| `GET /referrals`, `GET /referrals/{coordinationId}` | The referrals this stub sent messages on, each with its messages and ONIX's answers |
| `POST /referrals/{coordinationId}/messages` | Sends one more message on a referral, from whichever side sends it. Body: `{"action": "on_status", "lifecycleState": "BOOKING_CONFIRMED"}`, and optionally `messageId` |
| `POST /messages` | Sends one message as this facility, on a referral given in full. The other stub calls it |
| `GET /received[?path=...]`, `DELETE /received` | What this facility's ONIX routed to the stub, oldest first; for example `?path=/sygnal/deviation/flag` |
| `POST /beckn/{action}` | Beckn messages from this facility's ONIX: recorded, `200` ACK |
| `POST /sygnal/deviation/flag` | Flags from this facility's ONIX: recorded, `200` ACK; `400` NACK if not addressed to this facility |
| `GET /actuator/health` | Health |

## Scenarios

The times are from the scenario's start, and well inside the demonstration plan's deadlines (received 2 min, accepted 5 min, attended 15 min, completed 25 min). A breach comes only from a message left out. What the observer does during a scenario, such as stopping B's ONIX, is in [requirements.md](../../docs/requirements.md) section 3.

| Id | Messages |
|---|---|
| `AT-1` | `confirm`; `on_confirm` at 10 s; `on_status` `BOOKING_CONFIRMED` at 1 min, `ATTENDED` at 2 min, `CLOSED` at 3 min |
| `AT-2` | `confirm`; `on_confirm` at 10 s; then nothing |
| `AT-3` | On a referral from `AT-2`: `on_status` `BOOKING_CONFIRMED`. Also AT-10's message, and the end of `AT-15` |
| `AT-4` | `confirm` only. Stop B's ONIX first |
| `AT-5` | `confirm`; `on_confirm` `PROVIDER_CANCELLED` at 10 s |
| `AT-6` | `confirm`; `on_confirm` at 10 s; `on_status` `ATTENDED` at 1 min |
| `AT-7` | `confirm`; `on_confirm` at 10 s; `on_status` `BOOKING_CONFIRMED` at 1 min, and again at 70 s with another message id |
| `AT-13` | `confirm`; `on_confirm` at 10 s. Stop A's edge first |
| `AT-14` | `confirm` only |
| `AT-15` | As `AT-2`. End it with `AT-3` |

AT-9 (a) is any scenario with `stub.patient.enabled` set on both stubs.

For example, AT-2 and then AT-3:

```
curl -X POST http://hmis-stub-a:8080/scenarios/AT-2
# ... wait for the accepted deadline ...
curl -X POST "http://hmis-stub-a:8080/scenarios/AT-3?referral=ref-2e581c98"
curl "http://hmis-stub-b:8080/received?path=/sygnal/deviation/flag"
```

A message's `on_confirm` repeats its `confirm`'s message id. Any other message has a new one. Every message on a referral repeats its transaction, contract, `coordinationId` and urgency (A-2).

The stub keeps everything in memory. Its logs name messages by their ids, never by their content, so the privacy check finds no patient data in them.
