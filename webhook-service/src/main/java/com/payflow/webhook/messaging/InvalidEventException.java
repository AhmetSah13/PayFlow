package com.payflow.webhook.messaging;

/**
 * The message can never be processed successfully (malformed JSON, unsupported schema version, inconsistent
 * identifiers). It is sent to the dead letter topic without retries and changes no state.
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }

    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
