package io.kawa.demo.flows;

import java.util.List;

public record TeamGrants(String team, List<Acl> acls) {
}
