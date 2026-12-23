package org.openphc.cce.edge.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.validation.FieldError;

/**
 * The edge's own keys (cce-edge-service.md section 4) and the converter's (beckn-cce-converter.md
 * section 8): the defaults, and no start without the participant id, the ONIX caller's address, the
 * network id or the registry's address, or with an invalid value.
 */
class EdgePropertiesTest {

    private static final String PARTICIPANT = "cce.edge.participantId=hmis-a.example.org";
    private static final String ONIX = "cce.edge.onixCallerUrl=http://onix:8080/sygnal/caller";
    private static final String NETWORK = "cce.edge.network.id=sygnal.example.org/demo_network_registry";
    private static final String REGISTRY = "cce.edge.registry.url=https://registry.example.org/dedi";
    private static final String[] REQUIRED = {PARTICIPANT, ONIX, NETWORK, REGISTRY};
    private static final String[] REQUIRED_KEYS = {
            "cce.edge.participantId", "cce.edge.onixCallerUrl", "cce.edge.network.id", "cce.edge.registry.url"};

    @EnableConfigurationProperties(EdgeProperties.class)
    static class Binding {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @Test
    void hasTheDefaults() {
        runner.withPropertyValues(REQUIRED).run(context -> {
            assertThat(context).hasNotFailed();
            EdgeProperties properties = context.getBean(EdgeProperties.class);

            assertThat(properties.participantId()).isEqualTo("hmis-a.example.org");
            assertThat(properties.onixCallerUrl()).isEqualTo("http://onix:8080/sygnal/caller");
            assertThat(properties.onix().callTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.network().id()).isEqualTo("sygnal.example.org/demo_network_registry");
            assertThat(properties.registry().url()).isEqualTo("https://registry.example.org/dedi");
            assertThat(properties.registry().timeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.registry().cacheTtl()).isEqualTo(Duration.ofHours(1));
            assertThat(properties.outbox().interval()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.outbox().maxAttempts()).isEqualTo(20);
            assertThat(properties.outbox().maxBackoff()).isEqualTo(Duration.ofHours(1));
            assertThat(properties.converter().otlpPort()).isEqualTo(4317);
            assertThat(properties.converter().handoffActions())
                    .containsExactly("confirm", "on_confirm", "on_status", "on_update", "cancel");
            assertThat(properties.converter().maxAttempts()).isEqualTo(5);
            assertThat(properties.converter().initialBackoff()).isEqualTo(Duration.ofMillis(500));
        });
    }

    @Test
    void refusesToStartWithoutARequiredKey() {
        runner.run(context -> assertRefused(context, REQUIRED_KEYS));
        for (int missing = 0; missing < REQUIRED.length; missing++) {
            String[] others = new String[REQUIRED.length - 1];
            for (int i = 0, j = 0; i < REQUIRED.length; i++) {
                if (i != missing) {
                    others[j++] = REQUIRED[i];
                }
            }
            String key = REQUIRED_KEYS[missing];
            runner.withPropertyValues(others).run(context -> assertRefused(context, key));
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "cce.edge.participantId=                     | cce.edge.participantId",
            "cce.edge.onixCallerUrl=                     | cce.edge.onixCallerUrl",
            "cce.edge.onix.callTimeout=0s                | cce.edge.onix.callTimeout",
            "cce.edge.network.id=                        | cce.edge.network.id",
            "cce.edge.registry.url=                      | cce.edge.registry.url",
            "cce.edge.registry.timeout=0s                | cce.edge.registry.timeout",
            "cce.edge.registry.cacheTtl=0s               | cce.edge.registry.cacheTtl",
            "cce.edge.outbox.interval=0s                 | cce.edge.outbox.interval",
            "cce.edge.outbox.maxAttempts=0               | cce.edge.outbox.maxAttempts",
            "cce.edge.outbox.maxBackoff=500ms            | cce.edge.outbox.maxBackoff",
            "cce.edge.converter.otlpPort=-1              | cce.edge.converter.otlpPort",
            "cce.edge.converter.otlpPort=65536           | cce.edge.converter.otlpPort",
            "cce.edge.converter.handoffActions=          | cce.edge.converter.handoffActions",
            "cce.edge.converter.maxAttempts=0            | cce.edge.converter.maxAttempts",
            "cce.edge.converter.initialBackoff=0s        | cce.edge.converter.initialBackoff"})
    void refusesToStartWithAnInvalidValue(String setting, String key) {
        runner.withPropertyValues(REQUIRED).withPropertyValues(setting.strip()).run(context -> assertRefused(context, key));
    }

    /**
     * application.yml takes the required keys from CCE_EDGE_PARTICIPANT_ID, CCE_EDGE_ONIX_CALLER_URL,
     * CCE_EDGE_NETWORK_ID and CCE_EDGE_REGISTRY_URL. Unset, each is empty and refused, rather than the
     * placeholder's own text taken as its value.
     */
    @Test
    void takesTheRequiredKeysFromTheEnvironmentOnly() {
        ApplicationContextRunner withApplicationYml = runner.withInitializer(new ConfigDataApplicationContextInitializer());

        withApplicationYml.run(context -> assertRefused(context, REQUIRED_KEYS));
        withApplicationYml.withSystemProperties("CCE_EDGE_PARTICIPANT_ID=hmis-b.example.org",
                "CCE_EDGE_ONIX_CALLER_URL=http://onix-b:8080/sygnal/caller",
                "CCE_EDGE_NETWORK_ID=sygnal.example.org/demo_network_registry",
                "CCE_EDGE_REGISTRY_URL=https://registry.example.org/dedi").run(context -> {
            assertThat(context).hasNotFailed();
            EdgeProperties properties = context.getBean(EdgeProperties.class);
            assertThat(properties.participantId()).isEqualTo("hmis-b.example.org");
            assertThat(properties.onixCallerUrl()).isEqualTo("http://onix-b:8080/sygnal/caller");
            assertThat(properties.network().id()).isEqualTo("sygnal.example.org/demo_network_registry");
            assertThat(properties.registry().url()).isEqualTo("https://registry.example.org/dedi");
        });
    }

    private static void assertRefused(AssertableApplicationContext context, String... keys) {
        assertThat(context).hasFailed();
        Throwable failure = context.getStartupFailure();
        while (failure != null && !(failure instanceof BindValidationException)) {
            failure = failure.getCause();
        }
        assertThat(failure).as("a validation failure of the configuration").isNotNull();
        // The error names the field from the prefix, cce.edge.
        List<String> fields = ((BindValidationException) failure).getValidationErrors().getAllErrors().stream()
                .map(error -> "cce.edge." + ((FieldError) error).getField())
                .distinct()
                .toList();
        assertThat(fields).containsExactlyInAnyOrder(keys);
    }
}
