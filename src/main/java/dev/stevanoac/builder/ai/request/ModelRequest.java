package dev.stevanoac.builder.ai.request;

import com.google.gson.JsonObject;

import java.util.List;

/** One question for a provider: the model, the texts and pictures to send, and the shape of the answer. */
public interface ModelRequest {

    String model();

    String instructions();

    String input();

    List<byte[]> pictures();

    JsonObject schema();
}