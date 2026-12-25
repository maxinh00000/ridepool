package com.ridepool.group;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Group lifecycle settings (prefix {@code ridepool.groups}).
 *
 * @param confirmWindow       how long members get to confirm once a group forms
 * @param minConfirmWindow    never give anyone less than this to confirm (e.g. when joining late)
 * @param confirmBeforeDepart confirmations should close at least this long before the departure window
 */
@ConfigurationProperties("ridepool.groups")
public record GroupProperties(Duration confirmWindow, Duration minConfirmWindow, Duration confirmBeforeDepart) {

    public GroupProperties {
        if (confirmWindow == null) confirmWindow = Duration.ofHours(12);
        if (minConfirmWindow == null) minConfirmWindow = Duration.ofMinutes(15);
        if (confirmBeforeDepart == null) confirmBeforeDepart = Duration.ofHours(1);
    }
}
