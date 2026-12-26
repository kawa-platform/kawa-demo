package io.kawa.demo.flows;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/// One Kafka client of one application instance. A null `clientId` leaves it to Kafka.
public record ClientSpec(Type type, String clientId, String groupId, String transactionalId, List<String> topics) {

    public enum Type {
        PRODUCER, CONSUMER
    }

    /// One consumer per group and one producer for all writes. `instance` is 0-based.
    public static List<ClientSpec> forInstance(Application app, int instance) {
        String thread = app.name() + "-" + UUID.randomUUID() + "-StreamThread-1-";
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (Read read : app.reads()) {
            String group = switch (app.kind()) {
                case STREAMS -> app.name();
                case CONNECT_SINK -> "connect-" + app.name();
                case CONNECT_SOURCE, UNIDENTIFIED -> null;
                case PLAIN, TRANSACTIONAL, ENRICHER -> read.group();
            };
            groups.computeIfAbsent(group, _ -> new ArrayList<>()).add(read.topic());
        }
        List<ClientSpec> clients = new ArrayList<>();
        groups.forEach((group, topics) -> clients.add(new ClientSpec(Type.CONSUMER,
                app.defaultClientId() ? null : clientId(app, instance, thread + "consumer"),
                group, null, List.copyOf(topics))));
        if (!app.writes().isEmpty()) {
            clients.add(new ClientSpec(Type.PRODUCER, clientId(app, instance, thread + "producer"), null,
                    app.kind() == Kind.TRANSACTIONAL ? app.name() + "-" + instance : null,
                    app.writes().stream().map(Write::topic).toList()));
        }
        return List.copyOf(clients);
    }

    private static String clientId(Application app, int instance, String streamsClientId) {
        return switch (app.kind()) {
            case STREAMS -> streamsClientId;
            case CONNECT_SOURCE -> "connector-producer-" + app.name() + "-" + instance;
            case CONNECT_SINK -> "connector-consumer-" + app.name() + "-" + instance;
            case UNIDENTIFIED -> "rdkafka";
            case PLAIN, TRANSACTIONAL, ENRICHER -> app.name();
        };
    }
}
