package org.openphc.cce.stub.hmis.beckn;

/**
 * One message sent on a referral, and its sender's ONIX's answer.
 *
 * @param sentBy the facility that sent it, this one or the counter-party
 * @param answer the ONIX caller's answer, such as {@code HTTP 200}, or why there was none
 * @param ok     whether ONIX acknowledged it
 */
public record Sent(String action, String lifecycleState, String messageId, String sentAt, String sentBy,
        String answer, boolean ok) {
}
