package io.kawa.demo.flows;

/// An ACL in the admin API's terms. `pattern` is null for the cluster.
public record Acl(String resourceType, String pattern, String patternType, String operation) {
}
