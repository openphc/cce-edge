package org.openphc.cce.stub.hmis.beckn;

/**
 * One referral: what every message about it repeats. The seeker places it with {@code confirm}; the
 * provider answers with the same transaction, contract and urgency (A-2).
 *
 * @param coordinationId   the HealthReferral id of the referral, the edge's referral id
 * @param confirmMessageId the {@code confirm}'s message id, which its {@code on_confirm} repeats
 * @param seekerUri        the seeker's ONIX BAP receiver, the {@code bapUri}
 * @param providerUri      the provider's ONIX BPP receiver, the {@code bppUri}
 */
public record Referral(
        String coordinationId,
        String transactionId,
        String contractId,
        String urgency,
        String confirmMessageId,
        String seekerId,
        String seekerUri,
        String providerId,
        String providerUri) {
}
