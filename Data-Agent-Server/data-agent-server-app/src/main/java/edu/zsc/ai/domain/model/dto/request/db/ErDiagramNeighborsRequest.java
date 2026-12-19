package edu.zsc.ai.domain.model.dto.request.db;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record ErDiagramNeighborsRequest(
        @NotNull @Positive Long connectionId,
        @NotNull @Valid Table table,
        @NotNull @Pattern(regexp = "both|incoming|outgoing") String direction,
        @NotNull @Min(0) @Max(2) @Digits(integer = 1, fraction = 0) BigDecimal depth) {

    public record Table(
            @Size(max = 256) String catalog,
            @Size(max = 256) String schema,
            @NotBlank @Size(max = 256) String name) {
    }
}
