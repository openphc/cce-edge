package org.openphc.cce.stub.hmis.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.stub.hmis.HttpJson;
import org.openphc.cce.stub.hmis.MockHttp;
import org.openphc.cce.stub.hmis.StubProperties;
import org.openphc.cce.stub.hmis.TestProperties;
import org.openphc.cce.stub.hmis.beckn.BecknMessages;
import org.openphc.cce.stub.hmis.beckn.BecknSender;
import org.openphc.cce.stub.hmis.beckn.Dispatcher;
import org.openphc.cce.stub.hmis.beckn.Referrals;
import org.openphc.cce.stub.hmis.beckn.Sent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Scenarios run on A's stub, a thousand times faster than written: A's messages go to A's ONIX, B's to
 * B's stub, in the scenario's order.
 */
class ScenarioRunnerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final MockHttp onix = new MockHttp();
    private final MockHttp peer = new MockHttp();
    private Referrals referrals;

    @AfterEach
    void stop() {
        onix.close();
        peer.close();
    }

    @Test
    void runsAt1InOrderFromBothSides() throws Exception {
        peerSends();
        ScenarioRunner runner = runner(peer.url());

        ScenarioRunner.Run run = runner.start("AT-1", null, null);
        runner.awaitIdle(Duration.ofSeconds(5));

        assertThat(run.steps()).extracting(ScenarioRunner.PlannedStep::action)
                .containsExactly("confirm", "on_confirm", "on_status", "on_status", "on_status");
        List<MockHttp.Request> confirms = onix.requests("/bap/caller/confirm");
        assertThat(confirms).hasSize(1);
        assertThat(confirms.getFirst().body().at("/message/contract/contractAttributes/coordinationId").asString())
                .isEqualTo(run.referral().coordinationId());
        List<MockHttp.Request> asked = peer.requests("/messages");
        assertThat(asked).extracting(r -> r.body().path("action").asString() + " " + r.body().path("lifecycleState").asString(""))
                .containsExactly("on_confirm ", "on_status BOOKING_CONFIRMED", "on_status ATTENDED", "on_status CLOSED");
        assertThat(asked).allSatisfy(r -> assertThat(r.body().at("/referral/coordinationId").asString())
                .isEqualTo(run.referral().coordinationId()));
        assertThat(referrals.get(run.referral().coordinationId()).orElseThrow().messages())
                .extracting(Sent::action, Sent::ok)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("confirm", true),
                        org.assertj.core.groups.Tuple.tuple("on_confirm", true),
                        org.assertj.core.groups.Tuple.tuple("on_status", true),
                        org.assertj.core.groups.Tuple.tuple("on_status", true),
                        org.assertj.core.groups.Tuple.tuple("on_status", true));
    }

    @Test
    void continuesAReferralWithAt3() throws Exception {
        peerSends();
        ScenarioRunner runner = runner(peer.url());
        String referral = runner.start("AT-2", null, null).referral().coordinationId();
        runner.awaitIdle(Duration.ofSeconds(5));

        ScenarioRunner.Run run = runner.start("at-3", referral, null);
        runner.awaitIdle(Duration.ofSeconds(5));

        assertThat(run.referral().coordinationId()).isEqualTo(referral);
        List<MockHttp.Request> asked = peer.requests("/messages");
        assertThat(asked).hasSize(2);
        assertThat(asked.get(1).body().path("lifecycleState").asString()).isEqualTo("BOOKING_CONFIRMED");
        assertThat(onix.requests("/bap/caller/confirm")).hasSize(1);
    }

    @Test
    void refusesWhatItCannotRun() {
        ScenarioRunner runner = runner(peer.url());

        assertThatThrownBy(() -> runner.start("AT-99", null, null)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> runner.start("AT-3", null, null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("?referral=");
        assertThatThrownBy(() -> runner.start("AT-3", "ref-unknown", null)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> runner.start("AT-2", "ref-1", null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(onix.requests()).isEmpty();
    }

    @Test
    void runsOnlyItsOwnSideWithoutTheCounterPartysStub() throws Exception {
        ScenarioRunner runner = runner(null);

        assertThatThrownBy(() -> runner.start("AT-2", null, null)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stub.counterParty.stubUrl");
        runner.start("AT-4", null, "EMERGENCY");
        runner.awaitIdle(Duration.ofSeconds(5));

        assertThat(onix.requests("/bap/caller/confirm")).hasSize(1);
        assertThat(onix.requests().getFirst().body().at("/message/contract/contractAttributes/clinicalUrgencyTier")
                .asString()).isEqualTo("EMERGENCY");
    }

    @Test
    void recordsAStepTheCounterPartyDidNotSend() throws Exception {
        peer.answer(r -> new MockHttp.Reply(500, null));
        ScenarioRunner runner = runner(peer.url());

        String referral = runner.start("AT-2", null, null).referral().coordinationId();
        runner.awaitIdle(Duration.ofSeconds(5));

        List<Sent> sent = referrals.get(referral).orElseThrow().messages();
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1).ok()).isFalse();
        assertThat(sent.get(1).answer()).isEqualTo("counter-party stub: HTTP 500");
    }

    // ---------------------------------------------------------------- helpers

    /** B's stub, as A's runner sees it: it sends what it is asked and says so. */
    private void peerSends() {
        peer.answer(r -> {
            JsonNode body = r.body();
            Sent sent = new Sent(body.path("action").asString(), body.path("lifecycleState").asString(null),
                    "m-" + System.nanoTime(), "2026-12-05T08:00:00Z", TestProperties.B, "HTTP 200", true);
            return new MockHttp.Reply(200, JSON.writeValueAsString(sent));
        });
    }

    private ScenarioRunner runner(URI peerStub) {
        StubProperties properties = TestProperties.a(onix.url(), peerStub, false);
        Clock clock = Clock.systemUTC();
        HttpJson http = new HttpJson(JSON, properties);
        referrals = new Referrals();
        BecknMessages messages = new BecknMessages(properties, JSON, clock);
        BecknSender sender = new BecknSender(properties, messages, http, referrals, clock);
        Dispatcher dispatcher = new Dispatcher(properties, sender, http, JSON, referrals, clock);
        return new ScenarioRunner(messages, sender, dispatcher, referrals, properties, clock, 1000);
    }
}
