package io.kawa.demo.flows;

import org.apache.kafka.clients.consumer.CloseOptions;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/// Runs one application instance until `stop` opens: polls its consumers and produces at its share of the
/// scenario's rates. A transactional instance commits what it produced together with what it consumed. On any
/// failure it closes its clients and starts again.
final class InstanceRunner implements Runnable {

    private static final Duration TICK = Duration.ofMillis(250);
    private static final Duration TRANSACTION_INTERVAL = Duration.ofSeconds(2);
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(3);

    private final AppInstance instance;
    private final String bootstrap;
    private final CountDownLatch stop;

    InstanceRunner(AppInstance instance, String bootstrap, CountDownLatch stop) {
        this.instance = instance;
        this.bootstrap = bootstrap;
        this.stop = stop;
    }

    @Override
    public void run() {
        try {
            while (stop.getCount() > 0) {
                try {
                    runClients();
                } catch (Exception e) {
                    log("restarting in 5s: " + e);
                    stop.await(5, TimeUnit.SECONDS);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record Consumption(KafkaConsumer<byte[], byte[]> consumer, ClientSpec spec,
                               Map<TopicPartition, OffsetAndMetadata> uncommitted) {
    }

    private void runClients() throws InterruptedException {
        Application app = instance.application();
        List<Consumption> consumptions = new ArrayList<>();
        KafkaProducer<String, String> producer = null;
        String transactionalId = null;
        try {
            for (ClientSpec spec : ClientSpec.forInstance(app, instance.instance())) {
                if (spec.type() == ClientSpec.Type.PRODUCER) {
                    producer = producer(spec);
                    transactionalId = spec.transactionalId();
                } else {
                    consumptions.add(new Consumption(consumer(spec), spec, new HashMap<>()));
                }
            }
            boolean transactional = transactionalId != null;
            if (transactional) {
                producer.initTransactions();
            }
            for (Consumption consumption : consumptions) {
                subscribe(consumption);
            }

            double[] due = new double[app.writes().size()];
            long last = System.nanoTime();
            long committed = last;
            while (!stop.await(TICK.toMillis(), TimeUnit.MILLISECONDS)) {
                for (Consumption consumption : consumptions) {
                    for (ConsumerRecord<byte[], byte[]> record : consumption.consumer().poll(Duration.ZERO)) {
                        consumption.uncommitted().put(new TopicPartition(record.topic(), record.partition()),
                                new OffsetAndMetadata(record.offset() + 1));
                    }
                }
                long now = System.nanoTime();
                if (transactional && now - committed < TRANSACTION_INTERVAL.toNanos()) {
                    continue;
                }
                double elapsed = (now - last) / 1e9;
                last = now;
                committed = now;
                if (producer == null) {
                    continue;
                }
                if (transactional) {
                    producer.beginTransaction();
                }
                for (int i = 0; i < due.length; i++) {
                    Write write = app.writes().get(i);
                    due[i] += elapsed * rate(write) / app.instances();
                    for (; due[i] >= 1; due[i]--) {
                        send(producer, write);
                    }
                }
                if (transactional) {
                    for (Consumption consumption : consumptions) {
                        if (consumption.spec().groupId() != null && !consumption.uncommitted().isEmpty()) {
                            producer.sendOffsetsToTransaction(consumption.uncommitted(), consumption.consumer().groupMetadata());
                            consumption.uncommitted().clear();
                        }
                    }
                    producer.commitTransaction();
                }
            }
        } finally {
            if (producer != null) {
                producer.close(CLOSE_TIMEOUT);
            }
            consumptions.forEach(c -> c.consumer().close(CloseOptions.timeout(CLOSE_TIMEOUT)));
        }
    }

    private static double rate(Write write) {
        Burst burst = write.burst();
        boolean bursting = burst != null && System.currentTimeMillis() / 1000 % burst.every() < burst.seconds();
        return bursting ? write.rate() * burst.factor() : write.rate();
    }

    private void send(KafkaProducer<String, String> producer, Write write) {
        var random = ThreadLocalRandom.current();
        String value = "{\"id\":" + random.nextInt(1_000_000)
                + ",\"amount\":" + random.nextInt(1000)
                + ",\"priority\":\"" + (random.nextInt(10) == 0 ? "high" : "normal") + "\"";
        value += ",\"data\":\"" + "x".repeat(Math.max(0, write.size() - value.length() - 11)) + "\"}";
        producer.send(new ProducerRecord<>(write.topic(), Integer.toString(random.nextInt(1000)), value), (_, error) -> {
            if (error != null) {
                log("send to " + write.topic() + " failed: " + error);
            }
        });
    }

    private KafkaProducer<String, String> producer(ClientSpec spec) {
        Map<String, Object> config = config(spec);
        config.put("linger.ms", 100);
        config.put("buffer.memory", 4 * 1024 * 1024);
        config.put("max.block.ms", 10_000);
        if (spec.transactionalId() != null) {
            config.put("transactional.id", spec.transactionalId());
        }
        return new KafkaProducer<>(config, new StringSerializer(), new StringSerializer());
    }

    private KafkaConsumer<byte[], byte[]> consumer(ClientSpec spec) {
        Map<String, Object> config = config(spec);
        if (spec.groupId() != null) {
            config.put("group.id", spec.groupId());
        }
        config.put("enable.auto.commit", spec.groupId() != null && instance.application().kind() != Kind.TRANSACTIONAL);
        config.put("fetch.max.bytes", 1024 * 1024);
        config.put("max.partition.fetch.bytes", 256 * 1024);
        return new KafkaConsumer<>(config, new ByteArrayDeserializer(), new ByteArrayDeserializer());
    }

    /// Without a group there is nothing to subscribe to: the consumer assigns itself every partition.
    private static void subscribe(Consumption consumption) {
        if (consumption.spec().groupId() != null) {
            consumption.consumer().subscribe(consumption.spec().topics());
            return;
        }
        List<TopicPartition> partitions = consumption.spec().topics().stream()
                .flatMap(topic -> consumption.consumer().partitionsFor(topic).stream())
                .map(p -> new TopicPartition(p.topic(), p.partition()))
                .toList();
        consumption.consumer().assign(partitions);
        consumption.consumer().seekToEnd(partitions);
    }

    private Map<String, Object> config(ClientSpec spec) {
        String team = instance.application().team();
        Map<String, Object> config = new HashMap<>();
        config.put("bootstrap.servers", bootstrap);
        config.put("security.protocol", "SASL_PLAINTEXT");
        config.put("sasl.mechanism", "PLAIN");
        config.put("sasl.jaas.config", "org.apache.kafka.common.security.plain.PlainLoginModule required username=\""
                + team + "\" password=\"" + team + "-secret\";");
        if (spec.clientId() != null) {
            config.put("client.id", spec.clientId());
        }
        config.put("enable.metrics.push", false);
        config.put("metric.reporters", "");
        return config;
    }

    private void log(String message) {
        System.out.println(instance.application().name() + "/" + instance.instance() + ": " + message);
    }
}
