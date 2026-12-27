package dev.stevanoac.builder;

import java.io.IOException;
import java.util.function.Consumer;

/** A company whose models can design and describe builds. */
interface Provider {

    /** Makes one attempt and returns the answer's JSON. Blocks, so never call it on the main thread. */
    String design(ModelRequest request, Consumer<String> log) throws BuildException, IOException, InterruptedException;
}
