package com.ridepool.notify;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The words of every notification email. Pure functions of their inputs (no repositories, no
 * clock), so each one is unit-tested directly. Subjects lead with what changed, so the phone's
 * notification preview is enough.
 */
public final class NotificationTemplates {

    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

    /** What every group email needs to know about the group. */
    public record GroupInfo(UUID id, String destLabel, Instant windowStart, Instant windowEnd, Instant departAt,
                            Instant confirmDeadline, List<String> riderNames) {

        String dest() {
            return destLabel == null || destLabel.isBlank() ? "your destination" : destLabel.strip();
        }
    }

    private final String appUrl;
    private final ZoneId zone;

    public NotificationTemplates(String appUrl, ZoneId zone) {
        this.appUrl = appUrl;
        this.zone = zone;
    }

    // ================================================================== matching and confirmation

    public NotificationEmail matched(String name, GroupInfo g) {
        return groupEmail("You're matched for your ride to " + g.dest(), name)
                .para("We found co-riders for your trip to " + g.dest() + ", leaving " + window(g) + ". Riders:")
                .bullets(g.riderNames())
                .para(confirmLine(g))
                .action("Confirm your seat", groupUrl(g))
                .build();
    }

    public NotificationEmail memberJoined(String name, String who, GroupInfo g, boolean youConfirmed) {
        NotificationEmail.Builder b = groupEmail(who + " joined your ride to " + g.dest(), name)
                .para(who + " joined your group for " + g.dest() + ", leaving " + window(g) + ". Riders now:")
                .bullets(g.riderNames());
        if (!youConfirmed) b.para(confirmLine(g));
        return b.action(youConfirmed ? "Open the group" : "Confirm your seat", groupUrl(g)).build();
    }

    public NotificationEmail memberLeft(String name, String who, GroupInfo g) {
        String rest = g.riderNames().size() <= 1
                ? "You're the only rider left, so the group is open again. We'll email you when someone joins."
                : "The group still has " + g.riderNames().size() + " riders and the plan stays on.";
        return groupEmail(who + " left your ride to " + g.dest(), name)
                .para(who + " left your group for " + g.dest() + ".")
                .para(rest)
                .action("Open the group", groupUrl(g))
                .build();
    }

    public NotificationEmail locked(String name, GroupInfo g) {
        return groupEmail("Your ride to " + g.dest() + " is confirmed", name)
                .para("Everyone confirmed. Your ride to " + g.dest() + " leaves around " + when(departOrStart(g)) + ". Riders:")
                .bullets(g.riderNames())
                .para("Phone numbers are now visible in the group. Agree in the chat who books the cab; "
                        + "they record the fare in the app and everyone pays them back over UPI.")
                .action("Open the group", groupUrl(g))
                .build();
    }

    // ================================================================== fare

    public NotificationEmail booked(String name, String payer, long yourSharePaise, long totalPaise, GroupInfo g) {
        return groupEmail(payer + " booked the cab: your share is " + rupees(yourSharePaise), name)
                .para(payer + " booked the cab to " + g.dest() + " for " + rupees(totalPaise) + ". Your share is "
                        + rupees(yourSharePaise) + ", split by seats.")
                .para("Pay " + payer + " back over UPI from the group page: it opens your UPI app with the amount filled in.")
                .action("Pay your share", groupUrl(g))
                .build();
    }

    public NotificationEmail fareCorrected(String name, String payer, long yourSharePaise, long totalPaise, GroupInfo g) {
        return groupEmail("Fare corrected: your share is now " + rupees(yourSharePaise), name)
                .para(payer + " corrected the cab fare to " + g.dest() + " to " + rupees(totalPaise)
                        + ". Your share is now " + rupees(yourSharePaise) + ".")
                .action("Open the group", groupUrl(g))
                .build();
    }

    public NotificationEmail paid(String name, String who, long sharePaise, GroupInfo g) {
        return groupEmail(who + " says they paid you " + rupees(sharePaise), name)
                .para(who + " marked their share of " + rupees(sharePaise) + " for the ride to " + g.dest() + " as paid.")
                .para("Check your UPI app. If the money didn't arrive, mark it unpaid on the group page.")
                .action("Open the group", groupUrl(g))
                .build();
    }

    public NotificationEmail unpaid(String name, String payer, long sharePaise, GroupInfo g) {
        return groupEmail(payer + " hasn't received your " + rupees(sharePaise), name)
                .para(payer + " says your payment of " + rupees(sharePaise) + " for the ride to " + g.dest()
                        + " hasn't arrived. Check your UPI app's history, and pay again from the group page if it failed.")
                .action("Open the group", groupUrl(g))
                .build();
    }

    // ================================================================== trips

    public NotificationEmail tripExpired(String name, String destLabel, Instant departEarliest) {
        String dest = dest(destLabel);
        return NotificationEmail.builder("Your seat to " + dest + " was released")
                .greet(name)
                .para("You didn't confirm your seat for the ride to " + dest + " (" + when(departEarliest)
                        + ") before the deadline, so we took it as a no and removed your trip.")
                .para("Still need a ride? Post the trip again and we'll look for new co-riders.")
                .action("Post a trip", appUrl + "/trips/new")
                .footer(footer())
                .build();
    }

    public NotificationEmail tripReleased(String name, String destLabel, Instant departEarliest) {
        String dest = dest(destLabel);
        return NotificationEmail.builder("Still looking for co-riders to " + dest)
                .greet(name)
                .para("Not enough people confirmed the group for your ride to " + dest + " (" + when(departEarliest)
                        + "), so it was closed. You confirmed, so your trip is back in the pool.")
                .para("We'll email you as soon as we find a new match. Nothing to do for now.")
                .action("See your trips", appUrl + "/trips")
                .footer(footer())
                .build();
    }

    // ================================================================== formatting

    private NotificationEmail.Builder groupEmail(String subject, String name) {
        return NotificationEmail.builder(subject).greet(name).footer(footer());
    }

    private String confirmLine(GroupInfo g) {
        return g.confirmDeadline() == null
                ? "Confirm your seat in the app so the group can lock."
                : "Confirm your seat by " + when(g.confirmDeadline()) + ". If you don't, we'll assume you're not "
                  + "travelling and give your seat to someone else.";
    }

    private String footer() {
        return "You're getting this because you posted a trip on RidePool. "
                + "Turn these emails off in your profile: " + appUrl + "/profile";
    }

    private String groupUrl(GroupInfo g) {
        return appUrl + "/groups/" + g.id();
    }

    private static Instant departOrStart(GroupInfo g) {
        return g.departAt() != null ? g.departAt() : g.windowStart();
    }

    private static String dest(String label) {
        return label == null || label.isBlank() ? "your destination" : label.strip();
    }

    /** "Sat 27 Dec, 6:30 pm" in the configured zone. */
    String when(Instant t) {
        return ampm(DAY_TIME.format(t.atZone(zone)));
    }

    /** "Sat 27 Dec, 6:00 pm - 8:00 pm", or both full dates when the window crosses midnight. */
    String window(GroupInfo g) {
        if (g.windowStart() == null || g.windowEnd() == null) return "soon";
        ZonedDateTime a = g.windowStart().atZone(zone);
        ZonedDateTime b = g.windowEnd().atZone(zone);
        if (a.toLocalDate().equals(b.toLocalDate())) {
            return ampm(DAY_TIME.format(a)) + " - " + ampm(TIME.format(b));
        }
        return ampm(DAY_TIME.format(a)) + " - " + ampm(DAY_TIME.format(b));
    }

    /** "₹640" or "₹640.50". */
    static String rupees(long paise) {
        BigDecimal r = BigDecimal.valueOf(paise, 2);
        return "₹" + (paise % 100 == 0 ? r.setScale(0).toPlainString() : r.toPlainString());
    }

    private static String ampm(String s) {
        return s.replace("AM", "am").replace("PM", "pm");
    }
}
