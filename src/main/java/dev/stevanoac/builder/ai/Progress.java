package dev.stevanoac.builder.ai;

import java.util.function.Consumer;

/** Follows a request to a model. Gets each line for the log. Called from background threads. */
public interface Progress extends Consumer<String> {

    /** What is happening now, in a word or two. */
    default void step(String step) {
    }

    /** The next piece of the answer. */
    default void wrote(String piece) {
    }

    /** What the finished request used. Requests that were stopped early don't report it. */
    default void used(long tokens) {
    }
}
