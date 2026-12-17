package org.openphc.cce.stub.hmis.beckn;

import java.time.Clock;
import java.util.UUID;
import org.openphc.cce.stub.hmis.StubProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds HealthReferral v2.1 messages (A-2), shaped as the ones ONIX v1.9.4 accepted in the step 0
 * trial. Each carries every field the converter reads (docs/contracts/onix/audit-fields.yaml):
 * {@code coordinationId}, {@code lifecycleState} and {@code clinicalUrgencyTier} among them.
 *
 * <p>The participants are synthetic. With {@code stub.patient.enabled}, the patient participant carries
 * a name and an identifier, outside the audit fields (AT-9 (a)).
 */
@Component
public class BecknMessages {

    /** The {@code lifecycleState} of a message that names none. */
    public static final String DEFAULT_STATE = "ACTIVE";

    private final StubProperties properties;
    private final JsonMapper json;
    private final Clock clock;

    public BecknMessages(StubProperties properties, JsonMapper json, Clock clock) {
        this.properties = properties;
        this.json = json;
        this.clock = clock;
    }

    /** A new referral, placed by this facility with the counter-party. */
    public Referral newReferral(String urgency) {
        String transactionId = UUID.randomUUID().toString();
        return new Referral(
                "ref-" + transactionId.substring(0, 8),
                transactionId,
                "contract-" + transactionId,
                urgency != null ? urgency : properties.urgency(),
                UUID.randomUUID().toString(),
                properties.participantId(),
                StubProperties.strip(properties.publicOnixUrl()) + "/bap/receiver",
                properties.counterParty().id(),
                StubProperties.strip(properties.counterParty().publicOnixUrl()) + "/bpp/receiver");
    }

    /**
     * The message of this action on this referral.
     *
     * @param lifecycleState the referral's state; {@link #DEFAULT_STATE} if {@code null}
     * @param messageId      the message id; {@code null} for the action's own: a {@code confirm} and its
     *                       {@code on_confirm} share the referral's, any other message has a new one
     */
    public ObjectNode build(Referral referral, Action action, String lifecycleState, String messageId) {
        ObjectNode message = json.createObjectNode();
        ObjectNode context = message.putObject("context");
        context.put("version", "2.0.0");
        context.put("action", action.beckn());
        if (properties.becknNetworkId() != null && !properties.becknNetworkId().isBlank()) {
            context.put("networkId", properties.becknNetworkId());
        }
        context.put("bapId", referral.seekerId());
        context.put("bapUri", referral.seekerUri());
        context.put("bppId", referral.providerId());
        context.put("bppUri", referral.providerUri());
        context.put("transactionId", referral.transactionId());
        context.put("messageId", messageId != null ? messageId : messageId(referral, action));
        context.put("timestamp", clock.instant().toString());

        ObjectNode contract = message.putObject("message").putObject("contract");
        contract.put("id", referral.contractId());
        contract.putObject("status").put("code", "ACTIVE");
        ObjectNode commitment = contract.putArray("commitments").addObject();
        commitment.put("id", "commitment-1");
        commitment.putObject("status").putObject("descriptor").put("code", "ACTIVE");
        ObjectNode resource = commitment.putArray("resources").addObject();
        resource.put("id", "resource-1");
        resource.putObject("quantity").put("count", 1);
        ObjectNode offer = commitment.putObject("offer");
        offer.put("id", "offer-1");
        offer.putArray("resourceIds").add("resource-1");

        ArrayNode participants = contract.putArray("participants");
        participant(participants, "referrer-1", "Referring health worker", "FIELD_WORKER", "STUB", "referrer-1");
        Patient patient = patient(referral);
        participant(participants, "subject-1", patient.name(), "PATIENT", patient.system(), patient.identifier());

        ObjectNode attributes = contract.putObject("contractAttributes");
        attributes.put("@context", "https://schema.beckn.io/HealthReferral/v2.1/context.jsonld");
        attributes.put("@type", "hrf:HealthReferral");
        attributes.put("coordinationId", referral.coordinationId());
        attributes.put("lifecycleState", lifecycleState != null ? lifecycleState : DEFAULT_STATE);
        attributes.put("clinicalUrgencyTier", referral.urgency());
        attributes.put("healthServiceType", "PHYSICAL_CONSULTATION");
        ObjectNode criteria = attributes.putObject("targetCriteria");
        // A coded value needs @context and @type. ONIX finds no local schema for @type ServiceCategory,
        // so it fetches the @context's attributes.yaml: DHP-Specs' stub (step 0 trial).
        ObjectNode category = criteria.putObject("serviceCategory");
        category.put("@context", "https://raw.githubusercontent.com/beckn/DHP-Specs/7a117e4/devkit/stub/context.jsonld");
        category.put("@type", "ServiceCategory");
        category.put("code", "CONSULTATION");
        category.put("display", "Consultation");
        criteria.put("consultationModality", "IN_PERSON");
        return message;
    }

    private static String messageId(Referral referral, Action action) {
        return action == Action.CONFIRM || action == Action.ON_CONFIRM
                ? referral.confirmMessageId()
                : UUID.randomUUID().toString();
    }

    private record Patient(String name, String system, String identifier) {
    }

    /** The configured patient when enabled; otherwise a neutral subject, named after the referral. */
    private Patient patient(Referral referral) {
        StubProperties.Patient patient = properties.patient();
        return patient.enabled()
                ? new Patient(patient.name(), "MRN", patient.identifier())
                : new Patient("Referral subject", "STUB", "subject-" + referral.coordinationId());
    }

    private static void participant(ArrayNode participants, String id, String name, String role, String system,
            String value) {
        ObjectNode participant = participants.addObject();
        participant.put("id", id);
        participant.putObject("descriptor").put("name", name);
        ObjectNode attributes = participant.putObject("participantAttributes");
        attributes.put("@context", "https://schema.beckn.io/HealthParticipant/v2.1/context.jsonld");
        attributes.put("@type", "hpa:HealthParticipant");
        attributes.put("participantRole", role);
        ObjectNode healthId = attributes.putArray("healthIds").addObject();
        healthId.put("system", system);
        healthId.put("value", value);
    }
}
