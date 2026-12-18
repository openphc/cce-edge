package org.openphc.cce.edge.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The edge's own migrations in {@code db/edge} (C-4): the matcher's V1 to V8, with the protocol
 * service's tables at the top of V1, and the edge's V9.
 */
@Testcontainers
class EdgeMigrationsIT {

    private static final Path EDGE_MIGRATIONS = Path.of("src/main/resources/db/edge");
    private static final Path LIBS = Path.of("libs");
    private static final String SOURCE = "-- Source: ";
    private static final String END_OF_HEADER = "-- cce-edge: end of header";

    /** Every table of cce-edge-service.md section 5. */
    private static final Set<String> SECTION_5_TABLES = Set.of(
            "protocol_definition", "action_definition", "trigger_index",
            "matcher_event_log", "protocol_instance", "step_instance", "step_sla_state_transition",
            "deviation", "protocol_instance_history", "step_instance_history",
            "step_group_instance", "facility", "intelligence_event_log",
            "sygnal_deviation", "sygnal_outbox");

    /** V9 is the edge's own; the others are copies of the services' migrations. */
    private static final String EDGE_OWN = "V9__edge.sql";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @Test
    void migratesAnEmptyDatabaseToTheSection5Tables() throws SQLException {
        Flyway flyway = flyway();

        MigrateResult result = flyway.migrate();

        assertThat(result.success).isTrue();
        assertThat(Arrays.stream(flyway.info().applied()).map(MigrationInfo::getVersion).map(Object::toString))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9");

        try (Connection db = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            Set<String> tables = strings(db, """
                    SELECT table_name FROM information_schema.tables
                    WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'""");
            assertThat(tables).containsExactlyInAnyOrderElementsOf(SECTION_5_TABLES);

            // The protocol DDL comes first, so the matcher's reference to it resolves.
            assertThat(strings(db, """
                    SELECT conname FROM pg_constraint
                    WHERE confrelid = 'protocol_definition'::regclass AND contype = 'f'"""))
                    .contains("protocol_instance_protocol_definition_id_fkey",
                            "trigger_index_protocol_definition_id_fkey");

            // V5 ran outside a transaction and left a valid index.
            assertThat(strings(db, """
                    SELECT c.relname FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
                    WHERE c.relname = 'idx_sslt_due_order' AND i.indisvalid"""))
                    .containsExactly("idx_sslt_due_order");

            // V9: the C-11 index, unique and only over ACTIVE enrolments.
            assertThat(strings(db, """
                    SELECT pg_get_indexdef(indexrelid) FROM pg_index
                    WHERE indexrelid = 'uq_protocol_instance_active_enrollment'::regclass AND indisunique"""))
                    .containsExactly("CREATE UNIQUE INDEX uq_protocol_instance_active_enrollment ON public.protocol_instance"
                            + " USING btree (patient_id, protocol_definition_id) WHERE ((status)::text = 'ACTIVE'::text)");
            // V9: deviation.reported_at, for the notifier (C-14).
            assertThat(strings(db, """
                    SELECT data_type FROM information_schema.columns
                    WHERE table_name = 'deviation' AND column_name = 'reported_at'"""))
                    .containsExactly("timestamp with time zone");
            // V9: the two tables, column for column as sygnal-exchange.md section 4.
            assertThat(strings(db, """
                    SELECT column_name FROM information_schema.columns WHERE table_name = 'sygnal_deviation'"""))
                    .containsExactlyInAnyOrder("id", "participant_id", "counterparty_id", "referral_id",
                            "step_instance_id", "deviation_type", "severity", "expected_state", "observed_state",
                            "reporter_status", "respondent_status", "escalated_at", "report",
                            "created_at", "updated_at", "respondent_status_at");
            assertThat(strings(db, """
                    SELECT column_name FROM information_schema.columns WHERE table_name = 'sygnal_outbox'"""))
                    .containsExactlyInAnyOrder("id", "sygnal_deviation_id", "participant_id", "receiver_id",
                            "payload", "status", "failure_reason", "attempts", "next_attempt_at",
                            "last_status_code", "created_at", "sent_at");
            // One Sygnal deviation per step.
            assertThat(strings(db, """
                    SELECT conname FROM pg_constraint
                    WHERE conrelid = 'sygnal_deviation'::regclass AND contype = 'u'"""))
                    .containsExactly("sygnal_deviation_step_instance_id_key");
        }

        assertThat(flyway.migrate().migrationsExecuted).isZero();
    }

    /**
     * Rule 5 of the plan: copied code shows its origin, and only the header is new. Each file's
     * {@code -- Source:} lines name the files in libs/ it was copied from, in order. V9 is not a copy.
     */
    @Test
    void eachMigrationIsItsSourcesWithAHeader() throws IOException {
        List<Path> migrations;
        try (Stream<Path> files = Files.list(EDGE_MIGRATIONS)) {
            migrations = files.sorted().toList();
        }
        assertThat(migrations).extracting(p -> p.getFileName().toString()).containsExactly(
                "V1__initial_schema.sql",
                "V2__upgrade_from_monolith_schema.sql",
                "V3__met_condition_reached.sql",
                "V4__optional_steps_have_no_schedule.sql",
                "V5__sla_due_order_index.sql",
                "V6__history_ids_by_sequence_block.sql",
                "V7__met_at_the_due_date.sql",
                "V8__step_groups.sql",
                EDGE_OWN);

        for (Path migration : migrations) {
            if (migration.getFileName().toString().equals(EDGE_OWN)) {
                assertThat(Files.readString(migration)).doesNotContain(SOURCE);
                continue;
            }
            String text = Files.readString(migration);
            int end = text.indexOf(END_OF_HEADER + "\n\n");
            assertThat(end).as("%s has a cce-edge header", migration).isPositive();
            String header = text.substring(0, end);
            String body = text.substring(end + END_OF_HEADER.length() + 2);

            List<String> sources = new ArrayList<>();
            for (String line : header.lines().filter(l -> l.startsWith(SOURCE)).toList()) {
                // -- Source: <repository> <commit> <path>
                String[] parts = line.substring(SOURCE.length()).split(" ");
                assertThat(parts).as(line).hasSize(3);
                sources.add(Files.readString(LIBS.resolve(parts[0]).resolve(parts[2])));
            }
            assertThat(sources).as("%s names its sources", migration).isNotEmpty();
            assertThat(body).as("%s is its sources unchanged", migration).isEqualTo(String.join("\n", sources));
            assertThat(header.lines()).as("%s header", migration).allMatch(l -> l.startsWith("-- "));
        }
    }

    /**
     * D-33: the SLA evaluator saves a step it read before the matcher completed it, so its write would
     * undo the completion. V9's guard keeps the completion, and the evaluator's sla_status.
     */
    @Test
    void aStaleWriteKeepsTheStepsCompletion() throws SQLException {
        flyway().migrate();
        try (Connection db = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement sql = db.createStatement()) {
            String step = UUID.randomUUID().toString();
            String event = UUID.randomUUID().toString();
            createStep(sql, step, event);

            // The matcher completes the step.
            sql.executeUpdate("UPDATE step_instance SET step_status = 'COMPLETED', completed_at = '2026-12-18T10:00:00Z',"
                    + " completed_by_source = 'hmis-a', matched_event_id = '" + event + "' WHERE id = '" + step + "'");
            // The SLA evaluator writes back the whole row as it read it before, with its verdict.
            sql.executeUpdate("UPDATE step_instance SET step_status = 'NOT_STARTED', completed_at = NULL,"
                    + " completed_by_source = NULL, matched_event_id = NULL, sla_status = 'OVERDUE' WHERE id = '" + step + "'");

            try (ResultSet row = sql.executeQuery("SELECT step_status, completed_at, completed_by_source,"
                    + " matched_event_id, sla_status FROM step_instance WHERE id = '" + step + "'")) {
                assertThat(row.next()).isTrue();
                assertThat(row.getString("step_status")).isEqualTo("COMPLETED");
                assertThat(row.getObject("completed_at", OffsetDateTime.class).toInstant())
                        .isEqualTo(Instant.parse("2026-12-18T10:00:00Z"));
                assertThat(row.getString("completed_by_source")).isEqualTo("hmis-a");
                assertThat(row.getString("matched_event_id")).isEqualTo(event);
                assertThat(row.getString("sla_status")).isEqualTo("OVERDUE");
            }
        }
    }

    /** The guard changes nothing else: an open step is completed, and an open step's columns change. */
    @Test
    void theGuardLeavesOtherWritesAlone() throws SQLException {
        flyway().migrate();
        try (Connection db = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement sql = db.createStatement()) {
            String step = UUID.randomUUID().toString();
            createStep(sql, step, UUID.randomUUID().toString());

            sql.executeUpdate("UPDATE step_instance SET sla_status = 'OVERDUE' WHERE id = '" + step + "'");
            assertThat(strings(db, "SELECT step_status || ' ' || sla_status FROM step_instance WHERE id = '" + step + "'"))
                    .containsExactly("NOT_STARTED OVERDUE");
            sql.executeUpdate("UPDATE step_instance SET step_status = 'COMPLETED', completed_at = now() WHERE id = '" + step + "'");
            assertThat(strings(db, "SELECT step_status FROM step_instance WHERE id = '" + step + "'"))
                    .containsExactly("COMPLETED");
        }
    }

    /** A plan, an enrolment, a matched event and one open step of it. */
    private static void createStep(Statement sql, String step, String event) throws SQLException {
        String plan = UUID.randomUUID().toString();
        String enrolment = UUID.randomUUID().toString();
        sql.executeUpdate("INSERT INTO protocol_definition (id, url, version, status, definition)"
                + " VALUES ('" + plan + "', 'urn:test:" + plan + "', '1.0.0', 'ACTIVE', '{}')");
        sql.executeUpdate("INSERT INTO protocol_instance (id, patient_id, protocol_definition_id, enrolled_at, status)"
                + " VALUES ('" + enrolment + "', 'referral-" + step + "', '" + plan + "', now(), 'ACTIVE')");
        sql.executeUpdate("INSERT INTO matcher_event_log (id, cloudevents_id, source, processing_status)"
                + " VALUES ('" + event + "', 'confirm/" + event + "', 'hmis-a', 'MATCHED')");
        sql.executeUpdate("INSERT INTO step_instance (id, protocol_instance_id, action_id, step_status, required_behavior)"
                + " VALUES ('" + step + "', '" + enrolment + "', 'placed', 'NOT_STARTED', 'must')");
    }

    private static Flyway flyway() {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/edge")
                // V5 runs CREATE INDEX CONCURRENTLY, which PostgreSQL refuses inside a transaction,
                // and which waits for every open transaction to end. Flyway's transactional lock
                // would be one of them, so V5 would wait forever.
                .mixed(true)
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load();
    }

    private static Set<String> strings(Connection db, String sql) throws SQLException {
        Set<String> values = new TreeSet<>();
        try (Statement statement = db.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                values.add(rows.getString(1));
            }
        }
        return values;
    }
}
