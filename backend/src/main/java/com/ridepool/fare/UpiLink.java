package com.ridepool.fare;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Builds UPI payment deep links ({@code upi://pay?...}, NPCI's "UPI linking specification").
 * Opening one on a phone launches the user's UPI app (GPay, PhonePe, Paytm, BHIM...) with the payee,
 * amount and note filled in; the user still approves the payment with their own UPI PIN.
 * RidePool never touches the money.
 */
public final class UpiLink {

    /** Same rule as the users.upi_id CHECK constraint: handle@provider. */
    public static final Pattern UPI_ID = Pattern.compile("^[A-Za-z0-9._-]{2,200}@[A-Za-z][A-Za-z0-9]{1,63}$");
    private static final int MAX_NOTE = 50;      // longer notes get cut off or rejected by some apps
    private static final int MAX_NAME = 50;

    private UpiLink() {}

    public static boolean isValidUpiId(String upiId) {
        return upiId != null && UPI_ID.matcher(upiId).matches();
    }

    public static String pay(String payeeUpiId, String payeeName, long amountPaise, String note) {
        if (!isValidUpiId(payeeUpiId)) throw new IllegalArgumentException("Invalid UPI ID");
        if (amountPaise <= 0) throw new IllegalArgumentException("Amount must be positive");
        return "upi://pay?pa=" + payeeUpiId                       // safe as is: validated to [A-Za-z0-9._-@]
                + "&pn=" + encode(clip(payeeName, MAX_NAME))
                + "&am=" + rupees(amountPaise)
                + "&cu=INR"
                + "&tn=" + encode(clip(note, MAX_NOTE));
    }

    /** 64050 -> "640.50". UPI expects rupees with exactly two decimals. */
    public static String rupees(long paise) {
        return (paise / 100) + "." + String.format("%02d", paise % 100);
    }

    private static String clip(String s, int max) {
        String v = s == null ? "" : s.strip();
        return v.length() <= max ? v : v.substring(0, max);
    }

    /** Percent-encoding with %20 for spaces: several UPI apps show a literal '+' otherwise. */
    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
