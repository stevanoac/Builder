package dev.stevanoac.builder.error;

/** The model can't answer right now, so another model may work. */
public final class UnavailableException extends BuildException {

    /** Whether trying the same model again in a few seconds could help. False for usage limits and timeouts. */
    public final boolean retry;

    public UnavailableException(String message, boolean retry) {
        super(message);
        this.retry = retry;
    }
}
