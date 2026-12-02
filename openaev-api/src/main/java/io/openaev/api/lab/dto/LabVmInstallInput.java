package io.openaev.api.lab.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record LabVmInstallInput(
    @JsonProperty("lab_vm_name")
        @NotBlank
        @Size(max = 255)
        @Schema(description = "What the endpoint of the VM is called")
        String name,
    @JsonProperty("lab_vm_description")
        @Size(max = 2000)
        @Schema(description = "The description of the endpoint")
        String description,
    @JsonProperty("lab_vm_provider")
        @NotBlank
        @Size(max = 50)
        @Schema(
            description =
                "The provider the person picked, a label: the VM always runs on the lab provider")
        String provider,
    @JsonProperty("lab_vm_template")
        @NotBlank
        @Size(max = 255)
        @Schema(description = "The image of the VM marketplace the VM stands for")
        String template,
    @JsonProperty("lab_vm_tag_ids")
        @NotNull
        @ArraySchema(schema = @Schema(type = "string"))
        @Schema(description = "Tags of the endpoint, next to lab")
        List<String> tagIds) {}
