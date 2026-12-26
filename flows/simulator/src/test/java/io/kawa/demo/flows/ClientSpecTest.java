package io.kawa.demo.flows;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

import static io.kawa.demo.flows.ClientSpec.Type.CONSUMER;
import static io.kawa.demo.flows.ClientSpec.Type.PRODUCER;
import static io.kawa.demo.flows.Fixtures.app;
import static org.assertj.core.api.Assertions.assertThat;

class ClientSpecTest {

    private static final String UUID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    private final Scenario scenario = Fixtures.scenario();

    private List<ClientSpec> clients(String application, int instance) {
        return ClientSpec.forInstance(app(scenario, application), instance);
    }

    @Test
    void plainProducerIsNamedAfterTheApplicationAndWritesAllItsTopics() {
        assertThat(clients("order-service", 1)).containsExactly(new ClientSpec(
                PRODUCER, "order-service", null, null, List.of("orders.order.created", "audit.events")));
    }

    @Test
    void enricherHasAConsumerAndANonTransactionalProducer() {
        assertThat(clients("order-enricher", 0)).containsExactlyInAnyOrder(
                new ClientSpec(CONSUMER, "order-enricher", "order-enricher", null, List.of("orders.order.created")),
                new ClientSpec(PRODUCER, "order-enricher", null, null, List.of("orders.order.enriched")));
    }

    @Test
    void transactionalProducerHasATransactionalIdPerInstance() {
        assertThat(clients("ledger", 1)).containsExactlyInAnyOrder(
                new ClientSpec(CONSUMER, "ledger", "ledger", null, List.of("payments.payment.authorized")),
                new ClientSpec(PRODUCER, "ledger", null, "ledger-1", List.of("ledger.entry.booked")));
    }

    @Test
    void streamsClientsCarryTheProcessUuidAndTheApplicationIdAsGroup() {
        var first = clients("order-totals", 0);
        var consumer = first.stream().filter(c -> c.type() == CONSUMER).findFirst().orElseThrow();
        var producer = first.stream().filter(c -> c.type() == PRODUCER).findFirst().orElseThrow();

        assertThat(consumer.clientId()).matches("order-totals-" + UUID + "-StreamThread-1-consumer");
        assertThat(producer.clientId()).isEqualTo(consumer.clientId().replaceFirst("consumer$", "producer"));
        assertThat(consumer.groupId()).isEqualTo("order-totals");
        assertThat(consumer.topics()).containsExactly("orders.order.created", "order-totals-repartition");

        var uuid = Pattern.compile(UUID);
        var firstUuid = uuid.matcher(consumer.clientId()).results().findFirst().orElseThrow().group();
        assertThat(clients("order-totals", 1)).allSatisfy(c -> assertThat(c.clientId()).doesNotContain(firstUuid));
    }

    @Test
    void connectSourceTaskProducesWithoutAGroup() {
        assertThat(clients("payments-cdc", 2)).containsExactly(new ClientSpec(
                PRODUCER, "connector-producer-payments-cdc-2", null, null, List.of("payments.payment.authorized")));
    }

    @Test
    void connectSinkTasksShareTheConnectorGroup() {
        assertThat(clients("audit-archive", 1)).containsExactly(new ClientSpec(
                CONSUMER, "connector-consumer-audit-archive-1", "connect-audit-archive", null, List.of("audit.events")));
    }

    @Test
    void unidentifiedClientIsRdkafkaWithoutAGroup() {
        assertThat(clients("legacy-export", 0)).containsExactly(new ClientSpec(
                CONSUMER, "rdkafka", null, null, List.of("orders.order.created")));
    }

    @Test
    void defaultIdConsumerLeavesTheClientIdToKafka() {
        // unset, so the Java client sends consumer-<group>-<n>
        assertThat(clients("fraud-check", 0)).containsExactly(new ClientSpec(
                CONSUMER, null, "fraud-check", null, List.of("orders.eu.created")));
    }
}
