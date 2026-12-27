package dev.stevanoac.builder.error;

/** A build failed for a reason worth telling the player. The message is shown in chat. */
public class BuildException extends Exception {

    public BuildException(String message) {
        super(message);
    }
}
