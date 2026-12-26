package io.kawa.demo.flows;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReplicasTest {

    private final Scenario scenario = Fixtures.scenario();

    private List<AppInstance> all() {
        return scenario.applications().stream()
                .flatMap(a -> IntStream.range(0, a.instances()).mapToObj(i -> new AppInstance(a, i)))
                .toList();
    }

    @Test
    void oneReplicaRunsEveryInstance() {
        assertThat(Replicas.instancesFor(scenario, 0, 1)).containsExactlyElementsOf(all());
    }

    @Test
    void replicasSplitTheInstancesEvenlyWithoutOverlap() {
        var shares = IntStream.range(0, 3).mapToObj(r -> Replicas.instancesFor(scenario, r, 3)).toList();

        assertThat(shares.stream().flatMap(List::stream)).containsExactlyInAnyOrderElementsOf(all());
        var sizes = shares.stream().mapToInt(List::size).summaryStatistics();
        assertThat(sizes.getMax() - sizes.getMin()).isLessThanOrEqualTo(1);
    }

    @Test
    void instancesOfOneApplicationLandOnDifferentReplicas() {
        for (int replica = 0; replica < 3; replica++) {
            assertThat(Replicas.instancesFor(scenario, replica, 3))
                    .filteredOn(i -> i.application().name().equals("order-service"))
                    .hasSize(1);
        }
    }

    @Test
    void rejectsAReplicaOutsideTheSet() {
        assertThatThrownBy(() -> Replicas.instancesFor(scenario, 2, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Replicas.instancesFor(scenario, -1, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Replicas.instancesFor(scenario, 0, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
