package dev.stevanoac.builder;

/** A build failed for a reason worth telling the player. The message is shown in chat. */
class BuildException extends Exception {

    BuildException(String message) {
        super(message);
    }
}
