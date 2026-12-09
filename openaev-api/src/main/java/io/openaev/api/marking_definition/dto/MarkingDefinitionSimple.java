package io.openaev.api.marking_definition.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** A marking definition as an import report lists it: its order is a number, unlike the CSV row. */
public record MarkingDefinitionSimple(
    @JsonProperty("marking_definition_type") @NotBlank String type,
    @JsonProperty("marking_definition_definition") @NotBlank String definition,
    @JsonProperty("marking_definition_color") @NotBlank String color,
    @JsonProperty("marking_definition_order") @NotNull Integer order) {}
