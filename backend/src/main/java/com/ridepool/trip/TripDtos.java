package com.ridepool.trip;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

/** Request/response shapes for the trips API. Tenant and user never come from the body. */
public final class TripDtos {

    private TripDtos() {}

    public record CreateTripRequest(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double originLat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double originLng,
            @Size(max = 120) String originLabel,
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double destLat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double destLng,
            @Size(max = 120) String destLabel,
            @NotNull Instant departEarliest,
            @NotNull Instant departLatest,
            @Min(1) @Max(4) int seats,
            @Min(0) @Max(6) int bags,
            boolean womenOnly) {
    }

    public record TripResponse(
            UUID id,
            String originLabel,
            String destLabel,
            Instant departEarliest,
            Instant departLatest,
            int seats,
            int bags,
            boolean womenOnly,
            TripStatus status,
            UUID groupId,
            Instant createdAt) {

        static TripResponse from(TripRequest t) {
            return new TripResponse(t.getId(), t.getOriginLabel(), t.getDestLabel(),
                    t.getDepartEarliest(), t.getDepartLatest(), t.getSeats(), t.getBags(),
                    t.isWomenOnly(), t.getStatus(), t.getGroupId(), t.getCreatedAt());
        }
    }
}
