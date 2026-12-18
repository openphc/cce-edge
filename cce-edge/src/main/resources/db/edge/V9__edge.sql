-- cce-edge V9: the edge's own schema (cce-edge-service.md section 5). Not copied from a service:
-- V1 to V8 are the services' migrations, this one is the edge's.
--
--   1. The C-11 index: one ACTIVE enrolment per referral and plan.
--   2. deviation.reported_at, which the deviation notifier sets (C-14).
--   3. sygnal_deviation and sygnal_outbox, column for column as sygnal-exchange.md section 4.
--   4. A guard that keeps a step's completion when a stale write would undo it (D-33).

-- 1. C-11. The matcher looks for an ACTIVE enrolment and creates one if there is none, with no lock
-- and no unique key. Two first events of one referral processed at the same moment could each create
-- one: the converter posts an export's events at the same time (CR-13). With this index the second
-- insert fails, its transaction is rolled back and the intake answers 503; the converter posts the
-- event again, and it then finds the first enrolment. Only ACTIVE rows: a referral may have ended
-- enrolments beside its active one.
CREATE UNIQUE INDEX uq_protocol_instance_active_enrollment
    ON protocol_instance (patient_id, protocol_definition_id)
    WHERE status = 'ACTIVE';

-- 2. When the deviation notifier handled the row: sent a flag, or decided not to (sygnal-exchange.md
-- section 2.1). Null until then. The notifier claims rows with reported_at IS NULL, oldest
-- detected_at first; the partial index keeps that claim small as handled rows pile up.
ALTER TABLE deviation ADD COLUMN reported_at TIMESTAMPTZ;

CREATE INDEX idx_deviation_unreported ON deviation (detected_at) WHERE reported_at IS NULL;

-- 3. Each Sygnal deviation the edge has raised. Its id is the report's id, which every later flag
-- about the same deviation repeats.
CREATE TABLE sygnal_deviation (
    id                      UUID            NOT NULL,
    -- The served participant that raised it, and the counter-party it was raised against.
    participant_id          VARCHAR         NOT NULL,
    counterparty_id         VARCHAR         NOT NULL,
    -- The referral: the report's transitionRef.
    referral_id             VARCHAR         NOT NULL,
    -- The breached step. One Sygnal deviation per step.
    step_instance_id        UUID            NOT NULL,
    deviation_type          VARCHAR         NOT NULL,
    severity                VARCHAR         NOT NULL,
    -- The step's state; null for a step that reports none, such as received.
    expected_state          VARCHAR,
    observed_state          VARCHAR,
    reporter_status         VARCHAR         NOT NULL,
    -- From the counter-party's on_flag; null until one arrives.
    respondent_status       VARCHAR,
    respondent_status_at    TIMESTAMPTZ,
    -- When the deviation was sent to Case Management; null if it was not.
    escalated_at            TIMESTAMPTZ,
    -- The last report sent, without the envelope.
    report                  JSONB           NOT NULL,
    created_at              TIMESTAMPTZ     NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ     NOT NULL DEFAULT now(),

    CONSTRAINT sygnal_deviation_pkey PRIMARY KEY (id),
    CONSTRAINT sygnal_deviation_step_instance_id_key UNIQUE (step_instance_id),
    CONSTRAINT sygnal_deviation_step_instance_id_fkey
        FOREIGN KEY (step_instance_id) REFERENCES step_instance(id),
    CONSTRAINT sygnal_deviation_type_check CHECK (deviation_type IN ('NOT_RECEIVED', 'SLA_BREACH')),
    CONSTRAINT sygnal_deviation_severity_check CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH')),
    CONSTRAINT sygnal_deviation_reporter_status_check CHECK (reporter_status IN ('OPEN', 'CLOSED')),
    CONSTRAINT sygnal_deviation_respondent_status_check
        CHECK (respondent_status IN ('ACKNOWLEDGED', 'RESOLVED', 'DISPUTED'))
);

-- A referral's open deviations, closed together when a terminal step completes (plan-definition.md
-- section 2.4).
CREATE INDEX idx_sygnal_deviation_referral ON sygnal_deviation (referral_id);

-- Flags waiting to be sent, and those sent or given up. The payload is built when the row is queued;
-- the sender fills in context.receiverUri (sygnal-exchange.md section 5).
CREATE TABLE sygnal_outbox (
    id                      UUID            NOT NULL,
    sygnal_deviation_id     UUID            NOT NULL,
    -- The served participant whose ONIX caller sends it.
    participant_id          VARCHAR         NOT NULL,
    -- The counter-party, or Case Management.
    receiver_id             VARCHAR         NOT NULL,
    payload                 JSONB           NOT NULL,
    status                  VARCHAR         NOT NULL,
    -- Why a FAILED row failed; null otherwise.
    failure_reason          VARCHAR,
    attempts                INTEGER         NOT NULL DEFAULT 0,
    next_attempt_at         TIMESTAMPTZ     NOT NULL DEFAULT now(),
    last_status_code        INTEGER,
    created_at              TIMESTAMPTZ     NOT NULL DEFAULT now(),
    sent_at                 TIMESTAMPTZ,

    CONSTRAINT sygnal_outbox_pkey PRIMARY KEY (id),
    CONSTRAINT sygnal_outbox_sygnal_deviation_id_fkey
        FOREIGN KEY (sygnal_deviation_id) REFERENCES sygnal_deviation(id),
    CONSTRAINT sygnal_outbox_status_check CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    CONSTRAINT sygnal_outbox_failure_reason_check
        CHECK (failure_reason IN ('NOT_REGISTERED', 'REFUSED', 'GAVE_UP')),
    CONSTRAINT sygnal_outbox_failure_reason_only_when_failed
        CHECK ((status = 'FAILED') = (failure_reason IS NOT NULL))
);

-- The sender's claim: PENDING rows that are due.
CREATE INDEX idx_sygnal_outbox_due ON sygnal_outbox (next_attempt_at) WHERE status = 'PENDING';
-- Only the oldest pending row of each deviation and receiver is sent, so a closing flag never
-- overtakes the flag it closes.
CREATE INDEX idx_sygnal_outbox_pending_order
    ON sygnal_outbox (sygnal_deviation_id, receiver_id, created_at) WHERE status = 'PENDING';

-- 4. D-33. The SLA evaluator of cce-step-sla-service locks only the SLA transition row it fetches
-- (FOR NO KEY UPDATE OF the transition, SKIP LOCKED), reads the step with it, unlocked, and saves the
-- whole step row back when it writes sla_status. A completion the matcher commits in between is
-- overwritten: the step goes back to NOT_STARTED, loses its matched event, and is later judged MISSED.
-- The edge does not change the services' code (D-1), so the database keeps the completion instead.
-- Nothing in the services turns a COMPLETED step back to NOT_STARTED: a step is created NOT_STARTED and
-- only ever completed. So an update that would do so is a stale write: its other columns, such as
-- sla_status, are kept; the completion is restored.
CREATE FUNCTION keep_step_completion() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.step_status = 'COMPLETED' AND NEW.step_status IS DISTINCT FROM 'COMPLETED' THEN
        NEW.step_status := OLD.step_status;
        NEW.completed_at := OLD.completed_at;
        NEW.completed_by_source := OLD.completed_by_source;
        NEW.matched_event_id := OLD.matched_event_id;
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER step_instance_keep_completion
    BEFORE UPDATE ON step_instance
    FOR EACH ROW EXECUTE FUNCTION keep_step_completion();
