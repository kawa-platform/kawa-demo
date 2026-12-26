package io.kawa.demo.flows;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/// Applies an [InitPlan] through the gateway admin API. Every call is an upsert or treats "already exists" as
/// success, so it can run again.
final class GatewaySetup {

    private static final String APPLIED = "?consistency=applied";
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final JsonMapper json = new JsonMapper();
    private final String adminUrl;
    private final String redirectUri;
    private final String password;
    private String token;

    GatewaySetup(String adminUrl, String studioUrl, String password) {
        this.adminUrl = adminUrl;
        this.redirectUri = studioUrl + "/admin/auth/callback";
        this.password = password;
    }

    void apply(Scenario scenario) throws IOException, InterruptedException {
        InitPlan plan = InitPlan.of(scenario);
        token = login();

        // First, because governance judges every create below.
        exemptFromGovernance(plan);

        System.out.println("creating " + plan.topics().size() + " topics");
        createTopics(scenario, plan.topics());
        for (VirtualTopic virtual : plan.virtualTopics()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("type", "virtual");
            body.put("topic", virtual.topic());
            if (virtual.filter() != null) {
                body.put("valueFormat", Map.of("type", "json"));
                body.put("filter", Map.of("type", "cel", "expression", virtual.filter()));
            }
            call("PUT", "/topics/" + virtual.name() + APPLIED, body);
        }

        System.out.println("granting " + plan.grants().size() + " teams");
        for (SaslClient client : plan.clients()) {
            call("PUT", "/auth/clients/" + client.name() + APPLIED,
                    Map.of("mechanism", "PLAIN", "password", client.password()));
        }
        for (TeamGrants grants : plan.grants()) {
            call("PUT", "/rbac/roles/" + grants.team() + APPLIED,
                    Map.of("acls", grants.acls().stream().map(GatewaySetup::aclBody).toList()));
            call("PUT", "/rbac/groups/" + grants.team() + APPLIED,
                    Map.of("clients", List.of(grants.team()), "roles", List.of(grants.team())));
        }
        call("PUT", "/modules/" + plan.module(), Map.of("enabled", true));
        System.out.println("scenario ready, " + plan.module() + " is on");
    }

    /// Mission control's governance rules name its own domains and consumer groups. The scenario's teams and
    /// topic names are exempt from them; everything else stays governed.
    private void exemptFromGovernance(InitPlan plan) throws IOException, InterruptedException {
        String teams = celList(plan.clients().stream().map(SaslClient::name));
        String names = celList(Stream.concat(plan.topics().stream(), plan.virtualTopics().stream().map(VirtualTopic::name)));
        call("PUT", "/governance/exemptions/flows-scenario" + APPLIED, Map.of(
                "description", "The data flows scenario has its own naming.",
                "expression", Map.of("type", "CEL", "value", "principal in " + teams + " || topic.name in " + names)));
    }

    private static String celList(Stream<String> values) {
        return values.map(v -> "'" + v + "'").collect(Collectors.joining(",", "[", "]"));
    }

    private static Map<String, Object> aclBody(Acl acl) {
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("type", acl.resourceType());
        if (acl.pattern() != null) {
            resource.put("pattern", acl.pattern());
            resource.put("patternType", acl.patternType());
        }
        return Map.of("resource", resource, "operation", acl.operation());
    }

    private void createTopics(Scenario scenario, List<String> topics) throws IOException, InterruptedException {
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<?>> creations = new ArrayList<>();
            for (String topic : topics) {
                Map<String, Object> body = Map.of(
                        "type", "physical",
                        "name", topic,
                        "partitions", partitions(scenario, topic),
                        "replicationFactor", 1,
                        // Demo traffic never stops: keep the broker's disk small.
                        "configs", Map.of("retention.ms", "3600000", "segment.ms", "600000"));
                creations.add(executor.submit(() -> {
                    call("POST", "/topics", body, 409);
                    return null;
                }));
            }
            for (Future<?> creation : creations) {
                creation.get();
            }
        } catch (ExecutionException e) {
            throw new IOException(e.getCause().getMessage(), e.getCause());
        }
    }

    /// Enough for every instance of every reader to get a partition, and more for hot topics.
    private static int partitions(Scenario scenario, String topic) {
        double rate = scenario.applications().stream().flatMap(a -> a.writes().stream())
                .filter(w -> w.topic().equals(topic)).mapToDouble(Write::rate).sum();
        int readers = scenario.applications().stream()
                .filter(a -> a.reads().stream().anyMatch(r -> r.topic().equals(topic)))
                .mapToInt(Application::instances).max().orElse(1);
        return Math.max(readers, rate >= 20 ? 6 : 1);
    }

    private void call(String method, String path, Object body, int... alsoFine) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(adminUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status >= 300 && Arrays.stream(alsoFine).noneMatch(s -> s == status)) {
            throw new IOException(method + " " + path + " answered " + status + ": " + response.body());
        }
    }

    /// The OAuth authorization code flow with PKCE, playing studio's part as scripts/token.sh does.
    private String login() throws IOException, InterruptedException {
        byte[] random = new byte[48];
        new SecureRandom().nextBytes(random);
        String verifier = BASE64.encodeToString(random);
        String challenge;
        try {
            challenge = BASE64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        String state = verifier.substring(0, 16);

        HttpResponse<String> authorize = http.send(HttpRequest.newBuilder(URI.create(adminUrl
                + "/oauth/authorize?response_type=code&client_id=kawa-studio&redirect_uri=" + encode(redirectUri)
                + "&code_challenge=" + challenge + "&code_challenge_method=S256&state=" + state)).build(),
                HttpResponse.BodyHandlers.ofString());
        String location = authorize.headers().firstValue("Location")
                .orElseThrow(() -> new IOException("no redirect from /oauth/authorize: " + authorize.body()));

        HttpResponse<String> login = http.send(HttpRequest.newBuilder(URI.create(adminUrl + "/oauth/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                                "login_challenge", parameter(location, "login_challenge"),
                                "username", "admin@kawa",
                                "password", password))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        if (login.statusCode() != 200) {
            throw new IOException("admin login failed: " + login.statusCode() + " " + login.body());
        }
        String redirect = json.readTree(login.body()).path("redirect_to").asString();
        if (!state.equals(parameter(redirect, "state"))) {
            throw new IOException("state mismatch in the login redirect");
        }

        HttpResponse<String> tokens = http.send(HttpRequest.newBuilder(URI.create(adminUrl + "/oauth/token"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("grant_type=authorization_code&client_id=kawa-studio"
                                + "&code=" + encode(parameter(redirect, "code"))
                                + "&redirect_uri=" + encode(redirectUri)
                                + "&code_verifier=" + verifier))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        if (tokens.statusCode() != 200) {
            throw new IOException("admin token request failed: " + tokens.statusCode() + " " + tokens.body());
        }
        return json.readTree(tokens.body()).path("access_token").asString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, UTF_8);
    }

    private static String parameter(String url, String name) throws IOException {
        for (String pair : url.substring(url.indexOf('?') + 1).split("&")) {
            if (pair.startsWith(name + "=")) {
                return URLDecoder.decode(pair.substring(name.length() + 1), UTF_8);
            }
        }
        throw new IOException("no " + name + " in " + url);
    }
}
