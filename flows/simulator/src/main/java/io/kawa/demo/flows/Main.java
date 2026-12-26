package io.kawa.demo.flows;

import javax.naming.Context;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.InitialDirContext;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        // Kafka clients log a lot at info. Set before the first logger exists.
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", env("LOG_LEVEL", "warn"));
        String mode = args.length == 1 ? args[0] : "";
        if (!mode.equals("init") && !mode.equals("run")) {
            System.err.println("usage: simulator init|run");
            System.exit(2);
        }
        Scenario scenario = Scenario.parse(Files.readString(Path.of(env("SCENARIO", "scenario.yaml"))))
                .expand(Scale.valueOf(env("SCALE", "large").toUpperCase(Locale.ROOT)));
        if (mode.equals("init")) {
            new GatewaySetup(env("ADMIN_URL", "http://localhost:8080"), env("STUDIO_URL", "http://localhost:5173"),
                    env("KAWA_ADMIN_PASSWORD", "admin")).apply(scenario);
        } else {
            run(scenario);
        }
    }

    private static void run(Scenario scenario) throws IOException, InterruptedException {
        int replicas = Integer.parseInt(env("REPLICAS", "1"));
        int replica = replica(replicas);
        String bootstrap = env("BOOTSTRAP", "localhost:9092");
        List<AppInstance> instances = Replicas.instancesFor(scenario, replica, replicas);
        System.out.println("replica " + replica + " of " + replicas + " runs " + instances.size() + " instances");

        var stop = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        // SIGTERM runs the hook, which waits for the instances to close their clients.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            stop.countDown();
            for (Thread thread : List.copyOf(threads)) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    return;
                }
            }
        }));
        for (AppInstance instance : instances) {
            Application app = instance.application();
            System.out.println("starting " + app.name() + "/" + instance.instance() + " (" + app.team() + ", " + app.kind() + ")");
            threads.add(Thread.ofVirtual().start(new InstanceRunner(instance, bootstrap, stop)));
            // Spread the group joins and connection setup.
            Thread.sleep(50);
        }
        stop.await();
    }

    /// REPLICA, or else the number compose puts at the end of the container's name (simulator-2), minus one.
    private static int replica(int replicas) throws IOException {
        String configured = System.getenv("REPLICA");
        if (configured != null && !configured.isBlank()) {
            return Integer.parseInt(configured);
        }
        if (replicas == 1) {
            return 0;
        }
        String name = containerName();
        Matcher suffix = Pattern.compile("-(\\d+)\\.").matcher(name);
        if (!suffix.find()) {
            throw new IllegalStateException("set REPLICA: no replica number in " + name);
        }
        return Integer.parseInt(suffix.group(1)) - 1;
    }

    /// Asks DNS for the name of this container's address. The hostname is the container id, and the hosts file
    /// would answer an InetAddress reverse lookup with that; Docker's DNS knows the name.
    private static String containerName() throws IOException {
        String[] octets = InetAddress.getLocalHost().getHostAddress().split("\\.");
        String reverse = String.join(".", List.of(octets).reversed()) + ".in-addr.arpa";
        var environment = new Hashtable<String, String>();
        environment.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.dns.DnsContextFactory");
        try {
            Attribute pointer = new InitialDirContext(environment).getAttributes(reverse, new String[]{"PTR"}).get("PTR");
            if (pointer == null) {
                throw new IOException("set REPLICA: no DNS name for " + reverse);
            }
            return pointer.get().toString();
        } catch (NamingException e) {
            throw new IOException("set REPLICA: DNS lookup of " + reverse + " failed", e);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
