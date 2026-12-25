package com.ridepool.fare;

import com.ridepool.fare.FareService.FareView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Fare split for a group. Amounts are integer paise in both directions (Rs 640.50 = 64050). */
@RestController
@RequestMapping("/api/v1/groups/{groupId}/fare")
public class FareController {

    public record FareRequest(@NotNull Long totalPaise) {}

    private final FareService fares;

    public FareController(FareService fares) {
        this.fares = fares;
    }

    @GetMapping
    public FareView get(@PathVariable UUID groupId) {
        return fares.get(groupId);
    }

    /** I booked the cab: record the fare and split it. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public FareView record(@PathVariable UUID groupId, @Valid @RequestBody FareRequest req) {
        return fares.record(groupId, req.totalPaise());
    }

    /** Fix a mistyped fare (the payer, before anyone has paid). */
    @PutMapping
    public FareView correct(@PathVariable UUID groupId, @Valid @RequestBody FareRequest req) {
        return fares.correct(groupId, req.totalPaise());
    }

    @PostMapping("/shares/{userId}/paid")
    public FareView markPaid(@PathVariable UUID groupId, @PathVariable UUID userId) {
        return fares.markPaid(groupId, userId);
    }

    @DeleteMapping("/shares/{userId}/paid")
    public FareView markUnpaid(@PathVariable UUID groupId, @PathVariable UUID userId) {
        return fares.markUnpaid(groupId, userId);
    }
}
