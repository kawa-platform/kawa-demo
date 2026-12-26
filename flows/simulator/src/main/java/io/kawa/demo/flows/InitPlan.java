package io.kawa.demo.flows;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/// What the gateway needs before the scenario can run.
public record InitPlan(List<String> topics, List<SaslClient> clients, List<TeamGrants> grants,
                       List<VirtualTopic> virtualTopics, String module) {

    public static InitPlan of(Scenario scenario) {
        return new InitPlan(
                scenario.topics().stream().map(Topic::name).toList(),
                scenario.teams().stream().map(team -> new SaslClient(team, team + "-secret")).toList(),
                scenario.teams().stream().map(team -> grants(scenario, team)).toList(),
                scenario.applications().stream().flatMap(app -> app.virtualTopics().stream()).distinct().toList(),
                "data-flows");
    }

    private static TeamGrants grants(Scenario scenario, String team) {
        Set<Acl> acls = new LinkedHashSet<>();
        for (Application app : scenario.applications()) {
            if (!app.team().equals(team)) {
                continue;
            }
            app.reads().forEach(read -> acls.add(literal("TOPIC", read.topic(), "READ")));
            app.writes().forEach(write -> acls.add(literal("TOPIC", write.topic(), "WRITE")));
            for (ClientSpec client : ClientSpec.forInstance(app, 0)) {
                if (client.type() == ClientSpec.Type.CONSUMER && client.groupId() != null) {
                    acls.add(literal("GROUP", client.groupId(), "READ"));
                }
                if (client.transactionalId() != null) {
                    acls.add(new Acl("TRANSACTIONAL_ID", app.name() + "-", "PREFIXED", "WRITE"));
                }
            }
            if (!app.writes().isEmpty()) {
                acls.add(literal("CLUSTER", null, "IDEMPOTENT_WRITE"));
            }
        }
        return new TeamGrants(team, new ArrayList<>(acls));
    }

    private static Acl literal(String resourceType, String pattern, String operation) {
        return new Acl(resourceType, pattern, "LITERAL", operation);
    }
}
