package com.ridepool.notify;

import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Email notifications (prefix {@code ridepool.notifications}).
 *
 * @param enabled       run the notifier and dispatcher on this node
 * @param sender        {@code smtp} (default; reuses spring.mail.* and MAIL_FROM) or {@code capture} (tests)
 * @param appUrl        public URL of the web app, for links in emails, e.g. https://ridepool.duckdns.org
 * @param zone          time zone for times shown in emails
 * @param maxAge        events and unsent emails older than this are dropped: "you're matched" is useless
 *                      after the ride has gone (protects against a backlog after an outage)
 * @param maxAttempts   SMTP attempts per email before it is marked FAILED
 * @param claimIdle     take over stream messages another node left unacknowledged for this long
 * @param maxDeliveries stream deliveries of one event before it is dead-lettered
 */
@ConfigurationProperties("ridepool.notifications")
public record NotificationProperties(Boolean enabled, String sender, String appUrl, ZoneId zone, Duration maxAge,
                                     int maxAttempts, Duration claimIdle, int maxDeliveries) {

    public NotificationProperties {
        if (enabled == null) enabled = true;
        if (sender == null || sender.isBlank()) sender = "smtp";
        if (appUrl == null || appUrl.isBlank()) appUrl = "http://localhost:3000";
        appUrl = appUrl.endsWith("/") ? appUrl.substring(0, appUrl.length() - 1) : appUrl;
        if (zone == null) zone = ZoneId.of("Asia/Kolkata");
        if (maxAge == null) maxAge = Duration.ofHours(6);
        if (maxAttempts <= 0) maxAttempts = 5;
        if (claimIdle == null) claimIdle = Duration.ofSeconds(30);
        if (maxDeliveries <= 0) maxDeliveries = 5;
    }
}
