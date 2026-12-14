package io.openaev.api.threat_arsenal.dto;

import static io.openaev.config.AppConfig.MANDATORY_MESSAGE;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.Endpoint.PLATFORM_TYPE;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Payload.PAYLOAD_SOURCE;
import io.openaev.database.model.Payload.PAYLOAD_STATUS;
import io.openaev.database.model.PayloadArgument;
import io.openaev.database.model.PayloadPrerequisite;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.rest.payload.form.DetectionRemediationInput;
import io.openaev.rest.payload.output_parser.OutputParserInput;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Schema(discriminatorProperty = "action_type")
public record ThreatArsenalActionCreateInput(
    @NotBlank(message = MANDATORY_MESSAGE) @JsonProperty("action_type") String type,
    @NotBlank(message = MANDATORY_MESSAGE) @JsonProperty("action_name") String name,
    @NotNull(message = MANDATORY_MESSAGE) @JsonProperty("action_source") PAYLOAD_SOURCE source,
    @NotNull(message = MANDATORY_MESSAGE) @JsonProperty("action_status") PAYLOAD_STATUS status,
    @NotEmpty(message = MANDATORY_MESSAGE) @JsonProperty("action_platforms")
        PLATFORM_TYPE[] platforms,
    @NotNull @JsonProperty("action_execution_arch") Payload.PAYLOAD_EXECUTION_ARCH executionArch,
    @NotNull @JsonProperty("action_expectations") EXPECTATION_TYPE[] expectations,
    @JsonProperty("action_expected_security_platforms")
        @Schema(
            description =
                "Optional map of technical expectation type to the security platform types expected"
                    + " to fulfil it (e.g. {\"DETECTION\": [\"EDR\",\"XDR\"], \"PREVENTION\":"
                    + " [\"EDR\"]}). Empty or absent for a given type means any security platform.")
        Map<EXPECTATION_TYPE, List<SecurityPlatform.SECURITY_PLATFORM_TYPE>>
            expectedSecurityPlatforms,
    @JsonProperty("action_description") String description,
    @JsonProperty("command_executor") @Schema(types = {"string", "null"}) String executor,
    @JsonProperty("command_content") @Schema(types = {"string", "null"}) String content,
    @JsonProperty("executable_file") String executableFile,
    @JsonProperty("file_drop_file") String fileDropFile,
    @JsonProperty("dns_resolution_hostname") String hostname,
    @JsonProperty("action_arguments") List<PayloadArgument> arguments,
    @JsonProperty("action_prerequisites") List<PayloadPrerequisite> prerequisites,
    @JsonProperty("action_cleanup_executor") @Schema(types = {"string", "null"})
        String cleanupExecutor,
    @JsonProperty("action_cleanup_command") @Schema(types = {"string", "null"})
        String cleanupCommand,
    @JsonProperty("action_tags") List<String> tagIds,
    @JsonProperty("action_attack_patterns") List<String> attackPatternsIds,
    @JsonProperty("action_detection_remediations")
        @Schema(description = "List of detection remediation gaps for collectors")
        List<DetectionRemediationInput> detectionRemediations,
    @Valid @JsonProperty("action_output_parsers") @Schema(description = "Set of output parsers")
        Set<OutputParserInput> outputParsers,
    @NotNull(message = MANDATORY_MESSAGE)
        @JsonProperty("action_domains")
        @Schema(description = "Set list of domains")
        List<String> domainIds,
    @Valid
        @JsonProperty("action_remediation")
        @Schema(description = "Remediation of the action (Enterprise Edition)")
        ThreatArsenalRemediationInput remediation)
    implements CommonActionInput {}
