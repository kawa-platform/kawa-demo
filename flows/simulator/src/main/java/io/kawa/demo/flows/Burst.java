package io.kawa.demo.flows;

/// Every `every` seconds the rate is multiplied by `factor` for `seconds` seconds.
public record Burst(int every, int seconds, double factor) {
}
