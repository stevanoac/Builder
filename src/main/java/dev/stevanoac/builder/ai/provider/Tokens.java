package dev.stevanoac.builder.ai.provider;

import dev.stevanoac.builder.error.BuildException;

import java.io.IOException;

/** Access tokens for a signed-in account. Both methods block. */
interface Tokens {

    boolean signedIn();

    /** A usable access token, refreshed first if it is about to expire. */
    String accessToken() throws BuildException, IOException, InterruptedException;

    /** Called after the server rejected {@code rejected}. Refreshes, unless another thread already did. */
    String replace(String rejected) throws BuildException, IOException, InterruptedException;
}
