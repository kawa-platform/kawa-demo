package io.kawa.demo.flows;

import java.util.ArrayList;
import java.util.List;

/// Splits the scenario's application instances over simulator replicas, round-robin.
public final class Replicas {

    private Replicas() {
    }

    public static List<AppInstance> instancesFor(Scenario scenario, int replica, int replicas) {
        if (replica < 0 || replica >= replicas) {
            throw new IllegalArgumentException("replica " + replica + " is outside 0.." + (replicas - 1));
        }
        List<AppInstance> mine = new ArrayList<>();
        int index = 0;
        for (Application app : scenario.applications()) {
            for (int instance = 0; instance < app.instances(); instance++) {
                if (index++ % replicas == replica) {
                    mine.add(new AppInstance(app, instance));
                }
            }
        }
        return mine;
    }
}
