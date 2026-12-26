package io.kawa.demo.flows;

import java.util.List;

public record Application(String name, String team, Kind kind, int instances, boolean core, boolean defaultClientId,
                          List<Read> reads, List<Write> writes, List<VirtualTopic> virtualTopics) {

    public Application {
        kind = kind == null ? Kind.PLAIN : kind;
        instances = instances == 0 ? 1 : instances;
        reads = reads == null ? List.of() : List.copyOf(reads);
        writes = writes == null ? List.of() : List.copyOf(writes);
        virtualTopics = virtualTopics == null ? List.of() : List.copyOf(virtualTopics);
    }
}
