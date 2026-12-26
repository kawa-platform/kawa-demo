package io.kawa.demo.flows;

import org.junit.jupiter.api.Test;

import static io.kawa.demo.flows.Fixtures.app;
import static org.assertj.core.api.Assertions.assertThat;

class ScaleTest {

    @Test
    void smallKeepsCoreApplicationsAndTheTopicsTheyUse() {
        var small = Fixtures.scenario().expand(Scale.SMALL);

        assertThat(small.applications()).extracting(Application::name).containsExactly("order-service", "ledger");
        assertThat(small.topics()).extracting(Topic::name).containsExactlyInAnyOrder(
                "orders.order.created", "audit.events", "payments.payment.authorized", "ledger.entry.booked");
    }

    @Test
    void largeIsTheScenarioAsWritten() {
        var scenario = Fixtures.scenario();

        assertThat(scenario.expand(Scale.LARGE)).isEqualTo(scenario);
    }

    @Test
    void hugeRepeatsEverythingButSystemTopicsPerRegion() {
        var huge = Fixtures.scenario().expand(Scale.HUGE);

        // 6 business topics in 2 regions, plus _schemas once
        assertThat(huge.topics()).hasSize(13)
                .extracting(Topic::name)
                .contains("eu.orders.order.created", "us.orders.order.created", "eu.order-totals-repartition", "_schemas")
                .doesNotContain("orders.order.created", "eu._schemas")
                .doesNotHaveDuplicates();
        assertThat(huge.applications()).hasSize(16).extracting(Application::name)
                .contains("eu.ledger", "us.ledger")
                .doesNotContain("ledger");
        assertThat(huge.teams()).containsExactly("orders", "payments", "platform");
    }

    @Test
    void hugePrefixesTopicsGroupsAndVirtualTopicsOfEachRegion() {
        var huge = Fixtures.scenario().expand(Scale.HUGE);

        var ledger = app(huge, "us.ledger");
        assertThat(ledger.team()).isEqualTo("payments");
        assertThat(ledger.reads()).containsExactly(new Read("us.payments.payment.authorized", "us.ledger"));
        assertThat(ledger.writes()).containsExactly(new Write("us.ledger.entry.booked", 5, 256, null));
        assertThat(app(huge, "us.order-service").writes()).first()
                .isEqualTo(new Write("us.orders.order.created", 50, 512, new Burst(60, 10, 5)));
        var fraud = app(huge, "eu.fraud-check");
        assertThat(fraud.reads()).containsExactly(new Read("eu.orders.eu.created", "eu.fraud-check"));
        assertThat(fraud.virtualTopics()).containsExactly(
                new VirtualTopic("eu.orders.eu.created", "eu.orders.order.created", "value.region == \"eu\""));
    }
}
