package org.openphc.cce.stub.hmis.sygnal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.openphc.cce.stub.hmis.TestProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Section 3.2: B's answer to A's flag is the contract example. */
class FlagAnswererTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path EXAMPLES = Path.of("../../docs/contracts/examples");

    @Test
    void answersTheFlagAsTheContractExampleDoes() throws IOException {
        JsonNode flag = JSON.readTree(EXAMPLES.resolve("deviation-flag--accepted-overdue.json").toFile());
        JsonNode expected = JSON.readTree(EXAMPLES.resolve("deviation-on-flag--acknowledged.json").toFile());
        // The example's answer is sent at 08:00:21.
        FlagAnswerer answerer = answerer(Instant.parse("2026-12-05T08:00:21Z"));

        ObjectNode answer = answerer.answer(flag);

        assertThat(answer).isEqualTo(expected);
        // The flag itself is unchanged.
        assertThat(flag.path("context").path("action").asString()).isEqualTo("sygnal/deviation/flag");
    }

    @Test
    void doesNotAnswerAFlagFromAnyoneButTheCounterParty() throws IOException {
        ObjectNode flag = (ObjectNode) JSON.readTree(EXAMPLES.resolve("deviation-flag--accepted-overdue.json").toFile());
        ((ObjectNode) flag.get("context")).put("senderId", "someone-else.example.org");

        assertThatThrownBy(() -> answerer(Instant.now()).answer(flag))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("someone-else.example.org");
    }

    private static FlagAnswerer answerer(Instant now) {
        return new FlagAnswerer(TestProperties.b(URI.create("http://onix-b:8080"), null), null,
                Clock.fixed(now, ZoneOffset.UTC), Duration.ZERO);
    }
}
