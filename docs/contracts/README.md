# Contracts

Machine-readable parts of the specification set. Where a file here and the Markdown disagree, the Markdown wins and the file is corrected.

| Path | What it is | Specified in |
|---|---|---|
| [schemas/plan-definition.schema.json](schemas/plan-definition.schema.json) | JSON Schema of the FHIR PlanDefinition subset a plan uses, with the edge's extensions. Rules the schema cannot express are applied by `tools/check.py` | [plan-definition.md](../plan-definition.md) |
| [schemas/handoff-event.schema.json](schemas/handoff-event.schema.json) | JSON Schema of the hand-off event, the `data` of the CloudEvent the converter posts. Closed | [beckn-cce-converter.md](../beckn-cce-converter.md) section 4 |
| [examples/plans/](examples/plans/) | The referral plans: routine, urgent, emergency, and routine with demonstration timings | [plan-definition.md](../plan-definition.md) section 6 |
| [examples/handoff-cloudevent--on_status-accepted.json](examples/handoff-cloudevent--on_status-accepted.json) | The matcher's `CloudEventMessage` as the converter posts it, for an acceptance received by the seeker | [beckn-cce-converter.md](../beckn-cce-converter.md) section 5 |
| [examples/deviation-flag--accepted-overdue.json](examples/deviation-flag--accepted-overdue.json) | `sygnal/deviation/flag` raised by the seeker's edge when `accepted` is overdue | [sygnal-exchange.md](../sygnal-exchange.md) section 2.4 |
| [examples/deviation-on-flag--acknowledged.json](examples/deviation-on-flag--acknowledged.json) | `sygnal/deviation/on_flag` sent by the provider's HMIS | [sygnal-exchange.md](../sygnal-exchange.md) section 3.2 |
| [onix/audit-fields.yaml](onix/audit-fields.yaml) | The ONIX audit fields file, in `selective` mode: the only message paths ONIX exports to the converter | [beckn-cce-converter.md](../beckn-cce-converter.md) section 7 |
| [sygnal/sygnal-coordination-apis.yaml](sygnal/sygnal-coordination-apis.yaml) | The Sygnal coordination OpenAPI document, v0.9, pinned. ONIX's Sygnal modules load it (D-18), and the Sygnal examples are checked against it | [sygnal-exchange.md](../sygnal-exchange.md) |
| [tools/check.py](tools/check.py) | Checks all of the above | Below |

## Running the checks

```
python3 -I cce-edge-mvp/docs/contracts/tools/check.py
```

It needs `jsonschema` 4.x and `PyYAML`, and it checks:

1. each plan against its schema and rules P-2 to P-12;
2. each plan's offsets: a unit the matcher accepts, within range (P-7);
3. each plan's conditions against a matrix of hand-off events: which steps each event completes, in each plan, as [plan-definition.md](../plan-definition.md) section 6.1 states;
4. the example CloudEvent against the matcher's `CloudEventMessage` properties and the hand-off event schema;
5. the Sygnal examples against the pinned Sygnal v0.9 request schemas, and that the `on_flag` example answers the flag example with its `messageId` and `transactionId` (section 3.2 of [sygnal-exchange.md](../sygnal-exchange.md));
6. that the audit fields file is in `selective` mode and lists, for each hand-off action, exactly the message paths the converter reads.

The script's JSON logic evaluator implements only the operators P-8 allows. The matcher evaluates with Apache Johnzon; that the two agree on `null` is assumption A-6, which the edge's tests of the referral plans cover in the build. They do not agree on an `or` whose operands are all false, so every `or` ends with `false` (D-32).
