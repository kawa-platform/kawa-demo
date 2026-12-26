package io.kawa.demo.flows;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

final class Fixtures {

    static String yaml() {
        try (var in = Fixtures.class.getResourceAsStream("/test-scenario.yaml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Scenario scenario() {
        return Scenario.parse(yaml());
    }

    static Application app(Scenario scenario, String name) {
        return scenario.applications().stream()
                .filter(a -> a.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no application " + name));
    }
}
