package org.openphc.cce.edge.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The edge's own keys, {@code cce.edge.*} (cce-edge-service.md section 4). Each key is added with the
 * code that reads it.
 *
 * <p>The edge does not start without the participant id, the ONIX caller's address, the network id or
 * the registry's address: binding fails, and the message names the key. application.yml gives each an empty default, so that an unset
 * variable is refused rather than taken as the placeholder's own text.
 *
 * @param participantId the subscriber id of the facility this installation serves, the same for
 *                      Beckn and Sygnal (D-24). One per installation (D-31)
 * @param onixCallerUrl the Sygnal caller module of the installation's ONIX, which the edge's Sygnal
 *                      messages are posted to (C-15)
 * @param network       the network the Sygnal messages are sent in, and whose registry lists the
 *                      counter-parties (D-36)
 * @param registry      the DeDi service the network's registry is read from (C-15)
 * @param outbox        the outbox sender (C-15)
 */
@ConfigurationProperties(prefix = "cce.edge")
@Validated
public record EdgeProperties(
        @NotBlank String participantId,
        @NotBlank String onixCallerUrl,
        @DefaultValue @Valid Onix onix,
        @DefaultValue @Valid Network network,
        @DefaultValue @Valid Registry registry,
        @DefaultValue @Valid Outbox outbox,
        @DefaultValue @Valid Converter converter) {

    /** Calls to the installation's ONIX (C-15). */
    public record Onix(
            /** The wait for a connection and for ONIX's answer to a Sygnal message. */
            @DefaultValue("PT10S") @NotNull @DurationMin(millis = 1) Duration callTimeout) {
    }

    /** The Sygnal network (D-36). */
    public record Network(
            /**
             * The {@code networkId} of the Sygnal messages the edge sends, and the network's registry
             * as {@code <namespace>/<registry>}, such as
             * {@code sygnal.edge.mdtlabs.org/edge_demo_network_registry}.
             */
            @NotBlank String id) {
    }

    /** The DeDi service the outbox sender reads the network's registry from (C-15, D-36). */
    public record Registry(
            /** Such as {@code https://fabric.nfh.global/registry/dedi}. The edge reads {@code <url>/query/<network.id>}. */
            @NotBlank String url,
            /** The wait for a connection and for the registry's answer. */
            @DefaultValue("PT5S") @NotNull @DurationMin(millis = 1) Duration timeout,
            /** How long the registry's answer is used before it is read again. */
            @DefaultValue("PT1H") @NotNull @DurationMin(millis = 1) Duration cacheTtl) {
    }

    /** The outbox sender (sygnal-exchange.md section 5). */
    public record Outbox(
            /** The wait between two runs of the sender. */
            @DefaultValue("PT5S") @NotNull @DurationMin(millis = 1) Duration interval,
            /** Attempts per flag, the first included; then the flag is given up. */
            @DefaultValue("20") @Min(1) int maxAttempts,
            /** The longest wait before a retry: a retry waits {@code min(maxBackoff, 2^attempts s)}. */
            @DefaultValue("PT1H") @NotNull @DurationMin(seconds = 1) Duration maxBackoff) {
    }

    /** The audit converter (docs/beckn-cce-converter.md section 8). */
    public record Converter(
            /** The OTLP gRPC listener, for the installation's ONIX only (CR-1). {@code 0} picks a free port. */
            @DefaultValue("4317") @Min(0) @Max(65535) int otlpPort,
            /** CR-6: the Beckn actions that are referral hand-offs. */
            @DefaultValue({"confirm", "on_confirm", "on_status", "on_update", "cancel"})
            @NotEmpty List<@NotBlank String> handoffActions,
            /** CR-14: attempts per event, the first included. */
            @DefaultValue("5") @Min(1) int maxAttempts,
            /** CR-14: the wait before the second attempt; it doubles with each attempt after that. */
            @DefaultValue("PT0.5S") @NotNull @DurationMin(millis = 1) Duration initialBackoff) {
    }
}
