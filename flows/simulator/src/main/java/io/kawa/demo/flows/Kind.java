package io.kawa.demo.flows;

import com.fasterxml.jackson.annotation.JsonProperty;

public enum Kind {
    @JsonProperty("plain") PLAIN,
    @JsonProperty("transactional") TRANSACTIONAL,
    @JsonProperty("enricher") ENRICHER,
    @JsonProperty("streams") STREAMS,
    @JsonProperty("connect-source") CONNECT_SOURCE,
    @JsonProperty("connect-sink") CONNECT_SINK,
    @JsonProperty("unidentified") UNIDENTIFIED
}
