package dev.stevanoac.builder.error;

/** A design is bigger than max-size allows, so a smaller version or a higher limit would help. */
public final class TooBigException extends BuildException {

    /** How many blocks it needed along its longest side, as far as is known. */
    public final int size;

    public TooBigException(int size, int limit) {
        super("The AI's design was bigger than " + limit + " blocks across. Ask for something smaller.");
        this.size = size;
    }
}
