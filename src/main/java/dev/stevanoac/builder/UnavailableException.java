package dev.stevanoac.builder;

/** The model can't answer right now, so another model may work. */
final class UnavailableException extends BuildException {

    /** Whether trying the same model again in a few seconds could help. False for usage limits and timeouts. */
    final boolean retry;

    UnavailableException(String message, boolean retry) {
        super(message);
        this.retry = retry;
    }
}
