package dev.stevanoac.builder.ai.provider;

import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;

import java.io.IOException;
import java.util.function.Consumer;

/** A company whose models can design and describe builds. */
public interface Provider {

    /** Makes one attempt and returns the answer's JSON. Blocks, so never call it on the main thread. */
    String design(ModelRequest request, Consumer<String> log) throws BuildException, IOException, InterruptedException;
}
