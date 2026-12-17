package org.openphc.cce.stub.hmis;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The stub's configuration, under {@code stub.*}. One stub serves one facility (D-31), and knows one
 * counter-party: the other facility of the demonstration.
 *
 * @param participantId  this facility's subscriber id, the same for Beckn and Sygnal (D-24)
 * @param onixUrl        this facility's ONIX, as the stub reaches it: its callers are under this URL
 * @param publicOnixUrl  this facility's ONIX as the network reaches it: {@code bapUri} or {@code bppUri}
 *                       is this URL with {@code /bap/receiver} or {@code /bpp/receiver}
 * @param counterParty   the other facility
 * @param urgency        the {@code clinicalUrgencyTier} of a new referral; every answer repeats its
 *                       referral's (A-2). {@code ROUTINE} is the demonstration plan's
 * @param becknNetworkId the Beckn {@code networkId}, if the network uses one
 * @param patient        the patient data of AT-9 (a)
 * @param timeout        how long to wait for ONIX or the counter-party's stub
 */
@ConfigurationProperties("stub")
@Validated
public record StubProperties(
        @NotBlank String participantId,
        @NotNull URI onixUrl,
        @NotNull URI publicOnixUrl,
        @NotNull @Valid CounterParty counterParty,
        @DefaultValue("ROUTINE") @NotBlank String urgency,
        String becknNetworkId,
        @DefaultValue @Valid Patient patient,
        @DefaultValue("PT10S") @NotNull Duration timeout) {

    /**
     * @param id            its subscriber id
     * @param publicOnixUrl its ONIX as the network reaches it
     * @param stubUrl       its stub, which sends its side's messages in a scenario. Optional: without
     *                      it, this stub runs only its own side
     */
    public record CounterParty(@NotBlank String id, @NotNull URI publicOnixUrl, URI stubUrl) {
    }

    /**
     * AT-9 (a): when enabled, every Beckn message carries a patient name and identifier, in
     * {@code message.contract.participants}, outside the audit fields file. The privacy check then
     * searches for both strings.
     */
    public record Patient(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("Zarina Qwertyson") @NotBlank String name,
            @DefaultValue("MRN-7Q4X-0099") @NotBlank String identifier) {
    }

    /** The URL of one of this facility's ONIX callers, such as {@code bap/caller/confirm}. */
    public URI caller(String path) {
        return URI.create(strip(onixUrl) + "/" + path);
    }

    /** The URL as text, without a trailing slash, for a path to be appended. */
    public static String strip(URI url) {
        String text = url.toString();
        return text.endsWith("/") ? text.substring(0, text.length() - 1) : text;
    }
}
