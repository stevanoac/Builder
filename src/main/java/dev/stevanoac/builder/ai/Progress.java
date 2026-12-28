package dev.stevanoac.builder.ai;

import java.util.function.Consumer;

/** Follows a request to a model. Gets each line for the log. Called from background threads. */
public interface Progress extends Consumer<String> {

    enum Step {
        PREPARING("Preparing"), WAITING("Waiting for the AI"), THINKING("Thinking"), WRITING("Designing"),
        RETRYING("Trying again soon"), CHECKING("Checking the design");

        public final String label;

        Step(String label) {
            this.label = label;
        }
    }

    /** What is happening now. {@code detail} says more, such as what the model is thinking about, or is empty. */
    default void step(Step step, String detail) {
    }

    /** The next piece of the answer. */
    default void wrote(String piece) {
    }

    /** What the finished request used. {@code out} includes thinking. Requests that were stopped early don't report it. */
    default void used(long in, long out) {
    }
}
