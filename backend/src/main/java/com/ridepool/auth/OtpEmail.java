package com.ridepool.auth;

import java.time.Duration;

/**
 * The sign-in email. Plain text plus a simple HTML version (many campus mail apps show either).
 * The code goes in the subject too, so it is readable from the notification without opening the mail.
 * The content is all ours (digits and fixed text), so there is nothing user-supplied to escape.
 */
public record OtpEmail(String subject, String text, String html) {

    public static OtpEmail of(String code, Duration validFor) {
        long minutes = Math.max(1, validFor.toMinutes());
        String subject = code + " is your RidePool sign-in code";
        String text = """
                Your RidePool sign-in code is:

                    %s

                It expires in %d minutes. Enter it in the app to sign in.

                If you didn't try to sign in, ignore this email. Nobody can sign in without the code.
                RidePool will never ask you for this code by phone or chat.
                """.formatted(code, minutes);
        String html = """
                <!doctype html>
                <html><body style="margin:0;padding:24px;background:#f8fafc;font-family:Segoe UI,Helvetica,Arial,sans-serif;color:#0f172a">
                  <div style="max-width:420px;margin:0 auto;background:#ffffff;border:1px solid #e2e8f0;border-radius:16px;padding:28px">
                    <div style="font-weight:700;font-size:18px;color:#0f766e">RidePool</div>
                    <p style="font-size:15px;margin:20px 0 8px">Your sign-in code is</p>
                    <div style="font-family:Consolas,Menlo,monospace;font-size:34px;font-weight:700;letter-spacing:8px;margin:0 0 20px">%s</div>
                    <p style="font-size:14px;color:#475569;margin:0 0 16px">It expires in %d minutes. Enter it in the app to sign in.</p>
                    <p style="font-size:12px;color:#64748b;margin:0">If you didn't try to sign in, ignore this email. Nobody can sign in without the code.
                    RidePool will never ask you for this code by phone or chat.</p>
                  </div>
                </body></html>
                """.formatted(code, minutes);
        return new OtpEmail(subject, text, html);
    }
}
