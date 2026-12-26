package io.kawa.demo.flows;

/// A physical topic. System topics are not repeated per region.
public record Topic(String name, boolean system) {
}
