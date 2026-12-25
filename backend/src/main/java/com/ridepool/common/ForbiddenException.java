package com.ridepool.common;

/** The caller is allowed to see the resource but not to perform this action on it: 403. */
public class ForbiddenException extends RuntimeException {
    public ForbiddenException(String message) {
        super(message);
    }
}
