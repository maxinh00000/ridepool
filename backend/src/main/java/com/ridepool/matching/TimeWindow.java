package com.ridepool.matching;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** A departure window [earliest, latest], both inclusive. */
public record TimeWindow(Instant earliest, Instant latest) {

    public TimeWindow {
        if (earliest == null || latest == null) throw new IllegalArgumentException("window bounds required");
        if (latest.isBefore(earliest)) throw new IllegalArgumentException("latest must not be before earliest");
    }

    public Duration length() {
        return Duration.between(earliest, latest);
    }

    /** The common part of both windows, if any. */
    public Optional<TimeWindow> intersect(TimeWindow other) {
        Instant start = earliest.isAfter(other.earliest) ? earliest : other.earliest;
        Instant end = latest.isBefore(other.latest) ? latest : other.latest;
        return end.isBefore(start) ? Optional.empty() : Optional.of(new TimeWindow(start, end));
    }

    public Duration overlap(TimeWindow other) {
        return intersect(other).map(TimeWindow::length).orElse(Duration.ZERO);
    }
}
