package io.kawa.demo.flows;

/// `topic` may be a virtual topic. `group` is null where the kind decides it, or for a group-less consumer.
public record Read(String topic, String group) {
}
