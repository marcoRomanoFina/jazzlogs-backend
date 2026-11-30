package com.jazzlogs.backend.editorial.dto;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;


public record TrackEditorialRequest(
    @NotBlank String title,
    @NotNull @Positive Integer logNumber,
    @NotBlank String dek,
    List<BlockRequest> blocks
) {
}
