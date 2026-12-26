package io.kawa.demo.flows;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class InitPlanTest {

    private final InitPlan plan = InitPlan.of(Fixtures.scenario());

    private List<Acl> acls(String team) {
        return plan.grants().stream().filter(g -> g.team().equals(team)).findFirst().orElseThrow().acls();
    }

    private static Acl topic(String name, String operation) {
        return new Acl("TOPIC", name, "LITERAL", operation);
    }

    private static Acl group(String name) {
        return new Acl("GROUP", name, "LITERAL", "READ");
    }

    @Test
    void createsPhysicalTopicsOnly() {
        assertThat(plan.topics()).containsExactlyInAnyOrder(
                "orders.order.created", "orders.order.enriched", "payments.payment.authorized",
                "ledger.entry.booked", "order-totals-repartition", "audit.events", "_schemas");
    }

    @Test
    void createsOneSaslClientPerTeam() {
        assertThat(plan.clients()).containsExactly(
                new SaslClient("orders", "orders-secret"),
                new SaslClient("payments", "payments-secret"),
                new SaslClient("platform", "platform-secret"));
    }

    @Test
    void grantsEachTeamWhatItsApplicationsUse() {
        assertThat(plan.grants()).extracting(TeamGrants::team).containsExactly("orders", "payments", "platform");
        assertThat(acls("orders")).doesNotHaveDuplicates().contains(
                topic("orders.order.created", "WRITE"),
                topic("orders.order.created", "READ"),
                topic("audit.events", "WRITE"),
                group("order-enricher"),
                group("order-totals"),
                new Acl("CLUSTER", null, "LITERAL", "IDEMPOTENT_WRITE"))
                .doesNotContain(topic("ledger.entry.booked", "WRITE"), topic("audit.events", "READ"));
    }

    @Test
    void grantsTransactionalIdsVirtualTopicsAndConnectGroups() {
        assertThat(acls("payments")).contains(
                new Acl("TRANSACTIONAL_ID", "ledger-", "PREFIXED", "WRITE"),
                topic("orders.eu.created", "READ"),
                group("fraud-check"))
                // the virtual topic is the only way fraud-check may see the orders
                .doesNotContain(topic("orders.order.created", "READ"));
        assertThat(acls("platform")).contains(group("connect-audit-archive"), topic("audit.events", "READ"))
                .doesNotContain(new Acl("CLUSTER", null, "LITERAL", "IDEMPOTENT_WRITE"));
    }

    @Test
    void createsVirtualTopicsAndSwitchesDataFlowsOn() {
        assertThat(plan.virtualTopics()).containsExactly(
                new VirtualTopic("orders.eu.created", "orders.order.created", "value.region == \"eu\""));
        assertThat(plan.module()).isEqualTo("data-flows");
    }

    @Test
    void planIsTheSameEveryTime() {
        assertThat(InitPlan.of(Fixtures.scenario())).isEqualTo(plan);
    }
}
