package org.openphc.cce.edge;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.Test;
import org.openphc.cce.common.event.IntelligenceTriggerEvent;
import org.openphc.cce.common.kafka.IntelligenceTriggerProducer;
import org.openphc.cce.edge.kafka.NoKafkaIntelligenceTriggerProducer;
import org.openphc.cce.edge.support.PostgresIT;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Build step 1: the three services' beans start in one process against an empty PostgreSQL, with no
 * Kafka broker (C-1, C-3, C-4, C-12; R-7).
 */
class CceEdgeApplicationIT extends PostgresIT {

    @Autowired
    private ApplicationContext context;

    @Test
    void startsTheThreeServicesWithoutKafka() {
        assertThat(context.getBeanNamesForType(KafkaTemplate.class)).isEmpty();
        assertThat(context.getBeanNamesForType(org.openphc.cce.matcher.kafka.consumer.InboundEventConsumer.class)).isEmpty();
        assertThat(context.getBeanNamesForType(org.openphc.cce.matcher.config.KafkaConfig.class)).isEmpty();

        // Each service's application class is left out, so only the edge's scan runs.
        assertThat(context.getBeanNamesForType(org.openphc.cce.matcher.MatcherServiceApplication.class)).isEmpty();
        assertThat(context.getBeanNamesForType(org.openphc.cce.sla.StepSlaServiceApplication.class)).isEmpty();
        assertThat(context.getBeanNamesForType(org.openphc.cce.protocol.ProtocolServiceApplication.class)).isEmpty();

        // The entry points of the three services.
        assertThat(context.getBeanNamesForType(org.openphc.cce.matcher.service.MatcherEngine.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(org.openphc.cce.sla.service.SlaTransitionEvaluator.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(
                org.openphc.cce.protocol.web.controller.ProtocolDefinitionController.class)).hasSize(1);
    }

    @Test
    void namesBeansByTheirFullClassName() {
        assertThat(context.getBean("org.openphc.cce.matcher.service.ProtocolDefinitionService"))
                .isInstanceOf(org.openphc.cce.matcher.service.ProtocolDefinitionService.class);
        assertThat(context.getBean("org.openphc.cce.protocol.service.ProtocolDefinitionService"))
                .isInstanceOf(org.openphc.cce.protocol.service.ProtocolDefinitionService.class);
        assertThat(context.getBean("org.openphc.cce.matcher.domain.repository.ProtocolDefinitionRepository"))
                .isInstanceOf(org.openphc.cce.matcher.domain.repository.ProtocolDefinitionRepository.class);
        assertThat(context.getBean("org.openphc.cce.protocol.domain.repository.ProtocolDefinitionRepository"))
                .isInstanceOf(org.openphc.cce.protocol.domain.repository.ProtocolDefinitionRepository.class);
    }

    @Test
    void theTriggerProducerSendsNothing() {
        IntelligenceTriggerProducer producer = context.getBean(IntelligenceTriggerProducer.class);
        assertThat(producer).isExactlyInstanceOf(NoKafkaIntelligenceTriggerProducer.class);

        IntelligenceTriggerEvent event = IntelligenceTriggerEvent.builder()
                .id(UUID.randomUUID())
                .intelligenceEventId(UUID.randomUUID())
                .build();
        assertThat(producer.publishAndConfirm(event)).isFalse();
    }

    @Test
    void buildsTheSchemaFromDbEdge() {
        Flyway flyway = context.getBean(Flyway.class);
        assertThat(flyway.getConfiguration().getLocations())
                .extracting(Object::toString).containsExactly("classpath:db/edge");
        assertThat(Arrays.stream(flyway.info().applied()).map(MigrationInfo::getVersion).map(Object::toString))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9");
    }
}
