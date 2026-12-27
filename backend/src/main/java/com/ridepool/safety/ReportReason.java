package com.ridepool.safety;

/** Why someone was reported. Matches the CHECK constraint on user_reports.reason. */
public enum ReportReason {
    HARASSMENT, UNSAFE_BEHAVIOUR, NO_SHOW, DID_NOT_PAY, FAKE_PROFILE, SPAM, OTHER
}
