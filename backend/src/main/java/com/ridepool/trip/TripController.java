package com.ridepool.trip;

import com.ridepool.trip.TripDtos.CreateTripRequest;
import com.ridepool.trip.TripDtos.TripResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/trips")
public class TripController {

    private final TripService service;

    public TripController(TripService service) {
        this.service = service;
    }

    // Idempotency-Key is handled for every POST by common.IdempotencyFilter (docs/DESIGN.md section 8.5).
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TripResponse create(@Valid @RequestBody CreateTripRequest request) {
        return service.create(request);
    }

    @GetMapping("/mine")
    public List<TripResponse> mine() {
        return service.mine();
    }

    @PostMapping("/{id}/cancel")
    public TripResponse cancel(@PathVariable UUID id) {
        return service.cancel(id);
    }
}
