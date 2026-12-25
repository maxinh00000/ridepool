package com.ridepool.trip;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridepool.matching.TimeWindow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class TripServiceValidationTest {

    private static final Instant NOW = Instant.parse("2027-01-10T08:00:00Z");
    private final TripService service = new TripService(null, null, Clock.fixed(NOW, ZoneOffset.UTC));

    private static TimeWindow window(Duration fromNow, Duration length) {
        Instant start = NOW.plus(fromNow);
        return new TimeWindow(start, start.plus(length));
    }

    @Test
    void acceptsAReasonableWindow() {
        assertThatCode(() -> service.validateWindow(window(Duration.ofDays(3), Duration.ofHours(2))))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsPastWindows() {
        assertThatThrownBy(() -> service.validateWindow(window(Duration.ofHours(-1), Duration.ofHours(2))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsWindowsLongerThanSixHours() {
        assertThatThrownBy(() -> service.validateWindow(window(Duration.ofDays(1), Duration.ofHours(7))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsTripsTooFarAhead() {
        assertThatThrownBy(() -> service.validateWindow(window(Duration.ofDays(61), Duration.ofHours(1))))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
