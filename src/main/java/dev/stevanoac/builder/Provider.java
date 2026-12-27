package dev.stevanoac.builder;

import java.io.IOException;
import java.util.function.Consumer;

/** A company whose models can design builds. */
interface Provider {

    /** Makes one attempt and returns the design JSON. Blocks, so never call it on the main thread. */
    String design(DesignRequest request, Consumer<String> log) throws BuildException, IOException, InterruptedException;
}
