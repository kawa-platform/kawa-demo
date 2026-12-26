package io.kawa.demo.flows;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/// The company being simulated: teams, their applications and the topics between them.
public record Scenario(List<String> teams, List<String> regions, List<Topic> topics, List<Application> applications) {

    private static final YAMLMapper YAML = YAMLMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    public Scenario {
        teams = teams == null ? List.of() : List.copyOf(teams);
        regions = regions == null ? List.of() : List.copyOf(regions);
        topics = topics == null ? List.of() : List.copyOf(topics);
        applications = applications == null ? List.of() : List.copyOf(applications);
    }

    public static Scenario parse(String yaml) {
        Scenario scenario;
        try {
            scenario = YAML.readValue(yaml, Scenario.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("invalid scenario: " + e.getOriginalMessage(), e);
        }
        scenario.validate();
        return scenario;
    }

    private void validate() {
        Set<String> declared = new HashSet<>();
        for (Topic topic : topics) {
            require(declared.add(topic.name()), "duplicate topic " + topic.name());
        }
        Set<String> readable = new HashSet<>(declared);
        for (Application app : applications) {
            for (VirtualTopic virtual : app.virtualTopics()) {
                require(declared.contains(virtual.topic()),
                        "virtual topic " + virtual.name() + " is over unknown topic " + virtual.topic());
                require(!declared.contains(virtual.name()) && readable.add(virtual.name()),
                        "duplicate topic " + virtual.name());
            }
        }
        Set<String> names = new HashSet<>();
        for (Application app : applications) {
            String who = "application " + app.name();
            require(names.add(app.name()), "duplicate " + who);
            require(app.team() != null, who + " has no team");
            require(teams.contains(app.team()), who + " belongs to undeclared team " + app.team());
            require(app.instances() > 0, who + " needs at least one instance");
            for (Read read : app.reads()) {
                require(readable.contains(read.topic()), who + " reads unknown topic " + read.topic());
                require(app.kind() != Kind.STREAMS || read.group() == null,
                        who + " is a streams app: its group is its name, not " + read.group());
            }
            for (Write write : app.writes()) {
                require(declared.contains(write.topic()), who + " writes unknown topic " + write.topic());
                require(write.rate() >= 0 && write.size() >= 0, who + " has a negative rate or size on " + write.topic());
                Burst burst = write.burst();
                require(burst == null || burst.seconds() > 0 && burst.every() > burst.seconds() && burst.factor() > 1,
                        who + " has an invalid burst on " + write.topic() + ": needs every > seconds > 0 and factor > 1");
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    public Scenario expand(Scale scale) {
        return switch (scale) {
            case SMALL -> core();
            case LARGE -> this;
            case HUGE -> perRegion();
        };
    }

    private Scenario core() {
        List<Application> core = applications.stream().filter(Application::core).toList();
        Set<String> used = new LinkedHashSet<>();
        for (Application app : core) {
            app.reads().forEach(read -> used.add(read.topic()));
            app.writes().forEach(write -> used.add(write.topic()));
            app.virtualTopics().forEach(virtual -> used.add(virtual.topic()));
        }
        Scenario small = new Scenario(teams, regions, topics.stream().filter(t -> used.contains(t.name())).toList(), core);
        small.validate();
        return small;
    }

    private Scenario perRegion() {
        require(!regions.isEmpty(), "scale huge needs regions");
        Set<String> system = new HashSet<>();
        topics.stream().filter(Topic::system).forEach(t -> system.add(t.name()));
        List<Topic> allTopics = new ArrayList<>(topics.stream().filter(Topic::system).toList());
        List<Application> allApplications = new ArrayList<>();
        for (String region : regions) {
            String prefix = region + ".";
            topics.stream().filter(t -> !t.system()).forEach(t -> allTopics.add(new Topic(prefix + t.name(), false)));
            for (Application app : applications) {
                allApplications.add(new Application(prefix + app.name(), app.team(), app.kind(), app.instances(),
                        app.core(), app.defaultClientId(),
                        app.reads().stream().map(r -> new Read(
                                system.contains(r.topic()) ? r.topic() : prefix + r.topic(),
                                r.group() == null ? null : prefix + r.group())).toList(),
                        app.writes().stream().map(w -> new Write(
                                system.contains(w.topic()) ? w.topic() : prefix + w.topic(),
                                w.rate(), w.size(), w.burst())).toList(),
                        app.virtualTopics().stream().map(v -> new VirtualTopic(
                                prefix + v.name(),
                                system.contains(v.topic()) ? v.topic() : prefix + v.topic(),
                                v.filter())).toList()));
            }
        }
        return new Scenario(teams, regions, allTopics, allApplications);
    }
}
