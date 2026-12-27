package com.ridepool.notify;

/**
 * Sends one email synchronously; the dispatcher already runs off the request path.
 * Implementations: {@link SmtpEmailGateway}; tests plug in a capturing one.
 */
public interface EmailGateway {

    /**
     * @throws PermanentEmailFailure if retrying cannot help (e.g. a malformed address)
     * @throws RuntimeException      for anything else; the dispatcher retries with backoff
     */
    void send(OutgoingEmail email);

    record OutgoingEmail(String to, String subject, String text, String html) {}

    class PermanentEmailFailure extends RuntimeException {
        public PermanentEmailFailure(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
