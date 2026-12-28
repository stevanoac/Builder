package dev.stevanoac.builder.ai.provider;

import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;

import java.io.IOException;

/** A company whose models can design and describe builds. */
public interface Provider {

    /** Throws if a request can't work yet, such as when a key is missing. Quick, and sends nothing. */
    default void ready() throws BuildException {
    }

    /** Asks the provider whether the key or sign-in works, without using any tokens. Blocks. */
    default void test() throws BuildException, IOException, InterruptedException {
        ready();
    }

    /** Makes one attempt and returns the answer's JSON. Blocks, so never call it on the main thread. */
    String design(ModelRequest request, Progress log) throws BuildException, IOException, InterruptedException;
}
