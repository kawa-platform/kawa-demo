package io.kawa.demo.flows;

/// `rate` is records per second for the whole application, `size` the record value size in bytes.
public record Write(String topic, double rate, int size, Burst burst) {
}
