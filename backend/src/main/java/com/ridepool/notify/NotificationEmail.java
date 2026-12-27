package com.ridepool.notify;

import java.util.ArrayList;
import java.util.List;
import org.springframework.web.util.HtmlUtils;

/**
 * A rendered notification: subject, plain text and HTML built from the same parts, so the two
 * versions always say the same thing. Names and place labels are typed by users, so everything
 * that goes into the HTML is escaped, and line breaks are removed from the subject.
 */
public record NotificationEmail(String subject, String text, String html) {

    public static Builder builder(String subject) {
        return new Builder(subject);
    }

    public static final class Builder {
        private final String subject;
        private String greeting;
        private final List<Object> blocks = new ArrayList<>();   // String paragraph or List<String> bullets
        private String actionLabel;
        private String actionUrl;
        private String footer;

        private Builder(String subject) {
            this.subject = oneLine(subject);
        }

        public Builder greet(String name) {
            this.greeting = "Hi " + name + ",";
            return this;
        }

        public Builder para(String text) {
            blocks.add(text);
            return this;
        }

        public Builder bullets(List<String> items) {
            if (!items.isEmpty()) blocks.add(List.copyOf(items));
            return this;
        }

        public Builder action(String label, String url) {
            this.actionLabel = label;
            this.actionUrl = url;
            return this;
        }

        /** Shown small at the bottom: why you got this and how to stop it. */
        public Builder footer(String footer) {
            this.footer = footer;
            return this;
        }

        public NotificationEmail build() {
            StringBuilder text = new StringBuilder();
            StringBuilder html = new StringBuilder();
            html.append("<!doctype html>\n<html><body style=\"margin:0;padding:24px;background:#f8fafc;")
                .append("font-family:Segoe UI,Helvetica,Arial,sans-serif;color:#0f172a\">\n")
                .append("<div style=\"max-width:480px;margin:0 auto;background:#ffffff;border:1px solid #e2e8f0;")
                .append("border-radius:16px;padding:28px\">\n")
                .append("<div style=\"font-weight:700;font-size:18px;color:#0f766e\">RidePool</div>\n");

            if (greeting != null) {
                text.append(greeting).append("\n\n");
                html.append(p(esc(greeting), "15px", "#0f172a", "20px 0 8px"));
            }
            for (Object block : blocks) {
                if (block instanceof String s) {
                    text.append(s).append("\n\n");
                    html.append(p(esc(s), "15px", "#0f172a", "12px 0"));
                } else if (block instanceof List<?> items) {
                    html.append("<ul style=\"font-size:15px;margin:8px 0 12px;padding-left:20px\">\n");
                    for (Object item : items) {
                        text.append("  - ").append(item).append('\n');
                        html.append("<li style=\"margin:4px 0\">").append(esc(String.valueOf(item))).append("</li>\n");
                    }
                    html.append("</ul>\n");
                    text.append('\n');
                }
            }
            if (actionUrl != null) {
                text.append(actionLabel).append(": ").append(actionUrl).append("\n\n");
                html.append("<p style=\"margin:20px 0\"><a href=\"").append(esc(actionUrl))
                    .append("\" style=\"display:inline-block;background:#0f766e;color:#ffffff;text-decoration:none;")
                    .append("font-weight:600;padding:10px 18px;border-radius:10px\">")
                    .append(esc(actionLabel)).append("</a></p>\n");
            }
            if (footer != null) {
                text.append("--\n").append(footer).append('\n');
                html.append(p(esc(footer), "12px", "#64748b", "20px 0 0"));
            }
            html.append("</div>\n</body></html>\n");
            return new NotificationEmail(subject, text.toString(), html.toString());
        }

        private static String p(String escaped, String size, String color, String margin) {
            return "<p style=\"font-size:" + size + ";color:" + color + ";margin:" + margin + "\">" + escaped + "</p>\n";
        }
    }

    static String esc(String s) {
        return HtmlUtils.htmlEscape(s, "UTF-8");
    }

    /** No CR/LF or other control characters in a header, whatever a user typed as a place name. */
    static String oneLine(String s) {
        return s.replaceAll("\\p{Cntrl}+", " ").strip();
    }
}
