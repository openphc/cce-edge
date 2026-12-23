package org.openphc.cce.edge.sygnal.registry;

/**
 * The part of a participant's record in the network's registry that the outbox sender reads
 * (sygnal-exchange.md section 5).
 *
 * @param subscriberId {@code details.subscriber_id}
 * @param url          {@code details.url}: where the participant's ONIX receives messages, the flag's
 *                     {@code context.receiverUri}
 * @param state        {@code state}; only {@code live} may be sent to
 */
public record RegistryRecord(String subscriberId, String url, String state) {

    public static final String LIVE = "live";

    public boolean isLive() {
        return LIVE.equals(state) && url != null && !url.isBlank();
    }
}
