package io.openaev.rest.inject_expectation_trace.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

public record InjectExpectationTraceCountOutput(
    @JsonProperty("expectation_trace_count")
        @Schema(
            description = "Number of distinct traces",
            requiredMode = Schema.RequiredMode.REQUIRED)
        long count,
    @JsonProperty("expectation_trace_count_truncated")
        @Schema(
            description = "True when the collector found more events than it sent",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean truncated) {}
