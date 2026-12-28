package dev.stevanoac.builder.ai.provider;

import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;

import java.io.IOException;
import java.util.List;

/** A company whose models can design and describe builds. */
public interface Provider {

    /** Throws if a request can't work yet, such as when a key is missing. Quick, and sends nothing. */
    default void ready() throws BuildException {
    }

    /** Asks the provider whether the key or sign-in works, without using any tokens. Blocks. */
    default void test() throws BuildException, IOException, InterruptedException {
        ready();
    }

    /** Whether {@link #test} fails with a wrong key. */
    default boolean testChecksKey() {
        return true;
    }

    /** The models from the last {@link #fetchModels}. */
    default List<String> models() {
        return List.of();
    }

    /** Asks which models the account can use. Empties the list if there is no key or sign-in. Blocks. */
    default void fetchModels() throws BuildException, IOException, InterruptedException {
    }

    /** Makes one attempt and returns the answer's JSON. Blocks, so never call it on the main thread. */
    String design(ModelRequest request, Progress log) throws BuildException, IOException, InterruptedException;
}
