package org.openphc.cce.edge.sygnal.outbox;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.edge.sygnal.outbox.OutboxRow.FailureReason;
import org.openphc.cce.edge.sygnal.outbox.OutboxRow.Status;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code sygnal_outbox} (sygnal-exchange.md sections 4 and 5), in SQL: the claim needs
 * {@code FOR UPDATE SKIP LOCKED} and an ordering rule that JPA cannot express. It joins the caller's
 * transaction, JPA's included.
 */
@Repository
public class OutboxRepository {

    private static final String COLUMNS = """
            id, sygnal_deviation_id, participant_id, receiver_id, payload::text AS payload, status,
            failure_reason, attempts, next_attempt_at, last_status_code, created_at, sent_at""";

    private final JdbcClient jdbc;
    private final JsonMapper mapper;

    public OutboxRepository(JdbcClient jdbc, JsonMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /**
     * Queues a flag. {@code created_at} is the clock's time, not the transaction's start, so that two
     * flags queued in one transaction keep their order.
     */
    public UUID queue(UUID deviationId, String participantId, String receiverId, JsonNode payload) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO sygnal_outbox (id, sygnal_deviation_id, participant_id, receiver_id, payload,
                                                   status, created_at, next_attempt_at)
                        VALUES (:id, :deviation, :participant, :receiver, CAST(:payload AS jsonb),
                                'PENDING', clock_timestamp(), clock_timestamp())""")
                .param("id", id)
                .param("deviation", deviationId)
                .param("participant", participantId)
                .param("receiver", receiverId)
                .param("payload", mapper.writeValueAsString(payload))
                .update();
        return id;
    }

    /**
     * Claims one due {@code PENDING} row and locks it until the transaction ends. Rows another
     * transaction holds are skipped (N-5). A row is claimed only if it is the oldest pending row of
     * its deviation and receiver, so that a closing flag never overtakes the flag it closes, even while
     * that flag waits for a retry.
     */
    public Optional<OutboxRow> claimNext() {
        return jdbc.sql("SELECT " + COLUMNS + """

                         FROM sygnal_outbox o
                        WHERE o.status = 'PENDING'
                          AND o.next_attempt_at <= now()
                          AND NOT EXISTS (
                                SELECT 1 FROM sygnal_outbox e
                                 WHERE e.status = 'PENDING'
                                   AND e.sygnal_deviation_id = o.sygnal_deviation_id
                                   AND e.receiver_id = o.receiver_id
                                   AND (e.created_at, e.id) < (o.created_at, o.id))
                        ORDER BY o.next_attempt_at, o.created_at
                        LIMIT 1
                        FOR UPDATE SKIP LOCKED""")
                .query(this::row)
                .optional();
    }

    public void sent(UUID id, JsonNode payload, int attempts, int statusCode) {
        jdbc.sql("""
                        UPDATE sygnal_outbox
                           SET status = 'SENT', sent_at = now(), payload = CAST(:payload AS jsonb),
                               attempts = :attempts, last_status_code = :code
                         WHERE id = :id""")
                .param("id", id)
                .param("payload", mapper.writeValueAsString(payload))
                .param("attempts", attempts)
                .param("code", statusCode)
                .update();
    }

    public void failed(UUID id, JsonNode payload, int attempts, Integer statusCode, FailureReason reason) {
        jdbc.sql("""
                        UPDATE sygnal_outbox
                           SET status = 'FAILED', failure_reason = :reason, payload = CAST(:payload AS jsonb),
                               attempts = :attempts, last_status_code = :code
                         WHERE id = :id""")
                .param("id", id)
                .param("reason", reason.name())
                .param("payload", mapper.writeValueAsString(payload))
                .param("attempts", attempts)
                .param("code", statusCode)
                .update();
    }

    public void retryLater(UUID id, JsonNode payload, int attempts, Integer statusCode, Duration wait) {
        jdbc.sql("""
                        UPDATE sygnal_outbox
                           SET next_attempt_at = now() + make_interval(secs => :seconds),
                               payload = CAST(:payload AS jsonb), attempts = :attempts, last_status_code = :code
                         WHERE id = :id""")
                .param("id", id)
                .param("seconds", wait.toMillis() / 1000.0)
                .param("payload", mapper.writeValueAsString(payload))
                .param("attempts", attempts)
                .param("code", statusCode)
                .update();
    }

    public long countPending() {
        return jdbc.sql("SELECT count(*) FROM sygnal_outbox WHERE status = 'PENDING'").query(Long.class).single();
    }

    public Optional<OutboxRow> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sygnal_outbox WHERE id = :id").param("id", id)
                .query(this::row).optional();
    }

    private OutboxRow row(ResultSet rs, int rowNum) throws SQLException {
        String reason = rs.getString("failure_reason");
        Integer code = rs.getObject("last_status_code", Integer.class);
        return new OutboxRow(
                rs.getObject("id", UUID.class),
                rs.getObject("sygnal_deviation_id", UUID.class),
                rs.getString("participant_id"),
                rs.getString("receiver_id"),
                mapper.readTree(rs.getString("payload")),
                Status.valueOf(rs.getString("status")),
                reason == null ? null : FailureReason.valueOf(reason),
                rs.getInt("attempts"),
                rs.getObject("next_attempt_at", OffsetDateTime.class),
                code,
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("sent_at", OffsetDateTime.class));
    }
}
