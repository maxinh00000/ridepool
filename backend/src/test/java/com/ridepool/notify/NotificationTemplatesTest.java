package com.ridepool.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridepool.notify.NotificationTemplates.GroupInfo;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NotificationTemplatesTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final NotificationTemplates t = new NotificationTemplates("https://ride.example.edu", IST);
    private final UUID groupId = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private GroupInfo group(String dest, Instant start, Instant end, Instant deadline) {
        return new GroupInfo(groupId, dest, start, end, null, deadline, List.of("Asha", "Ravi"));
    }

    @Test
    void timesAreShownInTheConfiguredZone() {
        // 12:30 UTC = 18:00 IST
        GroupInfo g = group("Airport", Instant.parse("2026-12-26T12:30:00Z"), Instant.parse("2026-12-26T14:30:00Z"),
                Instant.parse("2026-12-26T06:30:00Z"));
        assertThat(t.window(g)).isEqualTo("Sat 26 Dec, 6:00 pm - 8:00 pm");
        NotificationEmail e = t.matched("Asha", g);
        assertThat(e.text()).contains("leaving Sat 26 Dec, 6:00 pm - 8:00 pm", "Confirm your seat by Sat 26 Dec, 12:00 pm");
    }

    @Test
    void aWindowAcrossMidnightShowsBothDays() {
        GroupInfo g = group("Airport", Instant.parse("2026-12-26T17:30:00Z"), Instant.parse("2026-12-26T19:30:00Z"), null);
        assertThat(t.window(g)).isEqualTo("Sat 26 Dec, 11:00 pm - Sun 27 Dec, 1:00 am");
    }

    @Test
    void rupeesDropZeroPaise() {
        assertThat(NotificationTemplates.rupees(64000)).isEqualTo("₹640");
        assertThat(NotificationTemplates.rupees(64050)).isEqualTo("₹640.50");
        assertThat(NotificationTemplates.rupees(5)).isEqualTo("₹0.05");
    }

    @Test
    void htmlEscapesWhatUsersTypedButTextKeepsIt() {
        GroupInfo g = new GroupInfo(groupId, "<script>x</script>", Instant.now(), Instant.now(), null, null,
                List.of("Bob & \"Co\""));
        NotificationEmail e = t.matched("<i>Eve</i>", g);
        assertThat(e.html()).doesNotContain("<script>", "<i>Eve</i>")
                .contains("&lt;script&gt;", "Bob &amp; &quot;Co&quot;", "Hi &lt;i&gt;Eve&lt;/i&gt;,");
        assertThat(e.text()).contains("<script>x</script>", "Bob & \"Co\"");
    }

    @Test
    void subjectsCannotCarryHeaderBreaks() {
        GroupInfo g = group("Airport\r\nBcc: victim@example.com", Instant.now(), Instant.now(), null);
        assertThat(t.locked("Asha", g).subject()).doesNotContain("\r", "\n")
                .isEqualTo("Your ride to Airport Bcc: victim@example.com is confirmed");
    }

    @Test
    void aMissingPlaceNameReadsNaturally() {
        GroupInfo g = group(null, Instant.now(), Instant.now(), null);
        assertThat(t.locked("Asha", g).subject()).isEqualTo("Your ride to your destination is confirmed");
    }

    @Test
    void everyEmailLinksToTheGroupAndExplainsHowToOptOut() {
        GroupInfo g = group("Airport", Instant.now(), Instant.now(), null);
        for (NotificationEmail e : List.of(t.matched("A", g), t.memberJoined("A", "Ravi", g, false), t.memberLeft("A", "Ravi", g),
                t.locked("A", g), t.booked("A", "Ravi", 100, 200, g), t.fareCorrected("A", "Ravi", 100, 200, g),
                t.paid("A", "Ravi", 100, g), t.unpaid("A", "Ravi", 100, g))) {
            assertThat(e.text()).as(e.subject()).contains("https://ride.example.edu/groups/" + groupId,
                    "https://ride.example.edu/profile");
        }
    }

    @Test
    void someoneAlreadyConfirmedIsNotAskedAgain() {
        GroupInfo g = group("Airport", Instant.now(), Instant.now(), Instant.now());
        assertThat(t.memberJoined("A", "Ravi", g, true).text()).doesNotContain("Confirm your seat");
        assertThat(t.memberJoined("A", "Ravi", g, false).text()).contains("Confirm your seat by");
    }
}
