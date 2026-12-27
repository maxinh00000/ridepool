package com.ridepool.safety;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Reporting and suspension (prefix {@code ridepool.safety}).
 *
 * @param autoSuspendReporters suspend automatically once this many <i>different</i> people have open
 *                             reports against someone within {@code reportWindow}; 0 turns it off.
 *                             Every reporter is a verified member of the same organization who shared
 *                             a group with that person, and an admin reviews every suspension.
 * @param reportWindow         how far back reports count towards automatic suspension
 */
@ConfigurationProperties("ridepool.safety")
public record SafetyProperties(Integer autoSuspendReporters, Duration reportWindow) {

    public SafetyProperties {
        if (autoSuspendReporters == null || autoSuspendReporters < 0) autoSuspendReporters = 3;
        if (reportWindow == null) reportWindow = Duration.ofDays(30);
    }
}
