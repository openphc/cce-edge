package org.openphc.cce.stub.hmis.beckn;

/**
 * A request to send one message on a referral: from an observer, or from the counter-party's stub,
 * which carries the referral in full.
 *
 * @param lifecycleState optional; {@code ACTIVE} if absent
 * @param messageId      optional; see {@link BecknMessages#build}
 */
public record MessageRequest(Referral referral, String action, String lifecycleState, String messageId) {
}
