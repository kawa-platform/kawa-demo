package io.kawa.demo.flows;

/// A virtual topic over the physical `topic`, with an optional CEL filter over the JSON value.
public record VirtualTopic(String name, String topic, String filter) {
}
