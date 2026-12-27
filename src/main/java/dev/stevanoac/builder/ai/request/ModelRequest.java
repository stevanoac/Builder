package dev.stevanoac.builder.ai.request;

import com.google.gson.JsonObject;
import dev.stevanoac.builder.error.BuildException;

import java.util.List;

/** One question for a provider: the model, the texts and pictures to send, and the shape of the answer. */
public interface ModelRequest {

    String model();

    String instructions();

    String input();

    List<byte[]> pictures();

    JsonObject schema();

    /** Throws if the answer can't be used anyway, judging by a piece of it. Called while the model is still writing. */
    default void check(String piece) throws BuildException {
    }
}