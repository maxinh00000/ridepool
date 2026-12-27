package com.ridepool.notify;

/** What an email is about. One per row; the planner decides which apply to an event. */
public enum NotificationKind {
    /** The matcher put your trip in a group: confirm your seat. */
    MATCHED,
    /** Someone joined a group you are in. */
    MEMBER_JOINED,
    /** Someone left a group you are in. */
    MEMBER_LEFT,
    /** Everyone confirmed: phone numbers are shared, time to book the cab. */
    LOCKED,
    /** A co-rider booked the cab: here is your share. */
    BOOKED,
    /** The payer corrected the fare: your share changed. */
    FARE_CORRECTED,
    /** To the payer: a co-rider says they paid you. */
    PAID,
    /** To a rider: the payer says your payment did not arrive. */
    UNPAID,
    /** You did not confirm in time; your trip was removed. */
    TRIP_EXPIRED,
    /** Too few people confirmed; your trip is back in the matching pool. */
    TRIP_RELEASED
}
