package io.kawa.demo.flows;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// The shipped flows/scenario.yaml. Maven runs tests in the module directory.
class RealScenarioTest {

    private static Scenario scenario;
    private static Scenario large;

    @BeforeAll
    static void load() throws IOException {
        scenario = Scenario.parse(Files.readString(Path.of("../scenario.yaml")));
        large = scenario.expand(Scale.LARGE);
    }

    @Test
    void eachScaleHasItsSize() {
        assertThat(scenario.expand(Scale.SMALL).topics()).hasSizeBetween(25, 40);
        assertThat(large.topics()).hasSizeBetween(90, 120);
        assertThat(large.applications()).hasSizeBetween(35, 50);
        assertThat(scenario.expand(Scale.HUGE).topics()).hasSizeBetween(450, 600);
        assertThat(large.teams()).hasSizeGreaterThanOrEqualTo(8);
    }

    @Test
    void hasAHubReadByThirtyApplications() {
        var readers = large.applications().stream()
                .flatMap(a -> a.reads().stream().map(Read::topic).distinct())
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

        assertThat(readers.values()).anyMatch(count -> count >= 30);
    }

    @Test
    void hasATopicWithSeveralConsumerGroups() {
        var groups = large.applications().stream()
                .flatMap(a -> ClientSpec.forInstance(a, 0).stream())
                .filter(c -> c.groupId() != null)
                .flatMap(c -> c.topics().stream().map(topic -> List.of(topic, c.groupId())))
                .distinct()
                .collect(Collectors.groupingBy(pair -> pair.get(0), Collectors.counting()));

        assertThat(groups.values()).anyMatch(count -> count >= 2);
    }

    @Test
    void hasExactlyOnceAndEnrichingPipelines() {
        assertThat(ofKind(Kind.TRANSACTIONAL)).anyMatch(a -> !a.reads().isEmpty() && !a.writes().isEmpty());
        assertThat(ofKind(Kind.ENRICHER)).anyMatch(a -> !a.reads().isEmpty() && !a.writes().isEmpty());
    }

    @Test
    void hasStreamsApplicationsWithInternalTopics() {
        assertThat(ofKind(Kind.STREAMS))
                .filteredOn(a -> uses(a, "-repartition") && uses(a, "-changelog"))
                .hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    void hasConnectorsWithSeveralTasks() {
        assertThat(ofKind(Kind.CONNECT_SOURCE)).anyMatch(a -> a.instances() >= 2);
        assertThat(ofKind(Kind.CONNECT_SINK)).anyMatch(a -> a.instances() >= 2);
    }

    @Test
    void hasUnidentifiedAndDefaultIdClientsAndABurst() {
        assertThat(ofKind(Kind.UNIDENTIFIED)).isNotEmpty();
        assertThat(large.applications()).anyMatch(Application::defaultClientId);
        assertThat(large.applications().stream().flatMap(a -> a.writes().stream())).anyMatch(w -> w.burst() != null);
    }

    @Test
    void hasATopicNobodyReadsAndOneNobodyWrites() {
        var virtual = virtualTopics().stream()
                .collect(Collectors.toMap(VirtualTopic::name, VirtualTopic::topic, (a, b) -> a));
        // reading a virtual topic reads the topic behind it
        var read = large.applications().stream()
                .flatMap(a -> a.reads().stream())
                .map(r -> virtual.getOrDefault(r.topic(), r.topic()))
                .collect(Collectors.toSet());
        var written = large.applications().stream()
                .flatMap(a -> a.writes().stream())
                .map(Write::topic)
                .collect(Collectors.toSet());

        assertThat(businessTopics()).anyMatch(t -> !read.contains(t));
        assertThat(businessTopics()).anyMatch(t -> !written.contains(t));
    }

    @Test
    void hasVirtualAndSystemTopics() {
        assertThat(virtualTopics().stream().map(VirtualTopic::name).distinct()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(large.topics()).contains(
                new Topic("_schemas", true),
                new Topic("connect-configs", true),
                new Topic("connect-offsets", true),
                new Topic("connect-status", true));
    }

    private static List<Application> ofKind(Kind kind) {
        return large.applications().stream().filter(a -> a.kind() == kind).toList();
    }

    private static boolean uses(Application app, String suffix) {
        return Stream.concat(app.reads().stream().map(Read::topic), app.writes().stream().map(Write::topic))
                .anyMatch(topic -> topic.endsWith(suffix));
    }

    private static List<VirtualTopic> virtualTopics() {
        return large.applications().stream().flatMap(a -> a.virtualTopics().stream()).toList();
    }

    private static Set<String> businessTopics() {
        return large.topics().stream().filter(t -> !t.system()).map(Topic::name).collect(Collectors.toSet());
    }
}
