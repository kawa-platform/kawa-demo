package io.kawa.demo.flows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.kawa.demo.flows.Fixtures.app;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScenarioTest {

    @Test
    void parsesTeamsTopicsAndApplications() {
        var scenario = Fixtures.scenario();

        assertThat(scenario.teams()).containsExactly("orders", "payments", "platform");
        assertThat(scenario.regions()).containsExactly("eu", "us");
        assertThat(scenario.topics()).hasSize(7).contains(new Topic("_schemas", true), new Topic("audit.events", false));
        var ledger = app(scenario, "ledger");
        assertThat(ledger.team()).isEqualTo("payments");
        assertThat(ledger.kind()).isEqualTo(Kind.TRANSACTIONAL);
        assertThat(ledger.instances()).isEqualTo(2);
        assertThat(ledger.core()).isTrue();
        assertThat(ledger.reads()).containsExactly(new Read("payments.payment.authorized", "ledger"));
        assertThat(ledger.writes()).containsExactly(new Write("ledger.entry.booked", 5, 256, null));
        assertThat(app(scenario, "payments-cdc").kind()).isEqualTo(Kind.CONNECT_SOURCE);
        assertThat(app(scenario, "audit-archive").kind()).isEqualTo(Kind.CONNECT_SINK);
    }

    @Test
    void defaultsOptionalFields() {
        var enricher = app(Fixtures.scenario(), "order-enricher");

        assertThat(enricher.instances()).isEqualTo(1);
        assertThat(enricher.core()).isFalse();
        assertThat(enricher.defaultClientId()).isFalse();
        assertThat(enricher.virtualTopics()).isEmpty();
        assertThat(app(Fixtures.scenario(), "legacy-export").writes()).isEmpty();
    }

    @Test
    void parsesVirtualTopicsWhichApplicationsMayRead() {
        var fraud = app(Fixtures.scenario(), "fraud-check");

        assertThat(fraud.virtualTopics()).containsExactly(
                new VirtualTopic("orders.eu.created", "orders.order.created", "value.region == \"eu\""));
        assertThat(fraud.defaultClientId()).isTrue();
    }

    @Test
    void parsesAnOptionalBurstOnAWrite() {
        var writes = app(Fixtures.scenario(), "order-service").writes();

        assertThat(writes).extracting(Write::burst).containsExactly(new Burst(60, 10, 5), null);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{every: 10, seconds: 10, factor: 5}",
            "{every: 5, seconds: 10, factor: 5}",
            "{every: 60, seconds: 0, factor: 5}",
            "{every: 60, seconds: -1, factor: 5}",
            "{every: 60, seconds: 10, factor: 1}",
            "{every: 60, seconds: 10, factor: 0.5}"})
    void rejectsABurstThatDoesNotBurst(String burst) {
        var yaml = Fixtures.yaml().replace("{every: 60, seconds: 10, factor: 5}", burst);

        assertThatThrownBy(() -> Scenario.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("burst").hasMessageContaining("order-service");
    }

    @Test
    void rejectsReadOfUnknownTopic() {
        var yaml = Fixtures.yaml().replace("reads: [{topic: audit.events}]", "reads: [{topic: nope.read}]");

        assertThatThrownBy(() -> Scenario.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nope.read").hasMessageContaining("audit-archive");
    }

    @Test
    void rejectsWriteToUnknownTopic() {
        var yaml = Fixtures.yaml().replace("{topic: ledger.entry.booked,", "{topic: nope.write,");

        assertThatThrownBy(() -> Scenario.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nope.write").hasMessageContaining("ledger");
    }

    @Test
    void rejectsVirtualTopicOverUnknownTopic() {
        var yaml = Fixtures.yaml().replace("topic: orders.order.created, filter", "topic: nope.physical, filter");

        assertThatThrownBy(() -> Scenario.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nope.physical");
    }

    @Test
    void rejectsApplicationWithoutTeam() {
        var yaml = Fixtures.yaml().replace("    team: platform\n    kind: unidentified", "    kind: unidentified");

        assertThatThrownBy(() -> Scenario.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("team").hasMessageContaining("legacy-export");
    }

    @Test
    void rejectsUndeclaredTeam() {
        var yaml = Fixtures.yaml().replace("team: platform\n    kind: unidentified", "team: ghosts\n    kind: unidentified");

        assertThatThrownBy(() -> Scenario.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ghosts");
    }
}
