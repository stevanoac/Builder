package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.Service;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;

import java.net.http.HttpRequest;
import java.util.Base64;
import java.util.List;

/** OpenAI's Responses API, which ChatGPT plans, OpenAI keys and OpenCode share. */
final class Responses {

    /** The address and the key, made anew for each attempt. */
    interface Post {
        HttpRequest.Builder start() throws BuildException;
    }

    /** An HTTP error that may be worth another attempt. */
    static class Rejected extends BuildException {

        final int status;
        final String param;

        Rejected(String message, int status, String param) {
            super(message);
            this.status = status;
            this.param = param;
        }
    }

    private Responses() {
    }

    static String design(ModelStream stream, String name, Post post, ModelStream.Errors errors, ModelRequest request, Progress log)
            throws BuildException, InterruptedException {
        try {
            return attempt(stream, name, post.start(), errors, request, true, log);
        } catch (Rejected e) {
            if (e.status != 400 || !e.param.startsWith("reasoning")) {
                throw e;
            }
            // Not every model or account can show what it thinks about.
            return attempt(stream, name, post.start(), errors, request, false, log);
        }
    }

    private static String attempt(ModelStream stream, String name, HttpRequest.Builder post, ModelStream.Errors errors, ModelRequest request,
                                  boolean reasoning, Progress log) throws BuildException, InterruptedException {
        post.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body(request, reasoning)));
        ModelStream.Draft draft = new ModelStream.Draft(name, request, log);
        StringBuilder refusal = new StringBuilder();
        return stream.stream(name, post, errors, log, event -> {
            switch (event.get("type").getAsString()) {
                case "response.output_text.delta" -> draft.append(event.get("delta").getAsString());
                case "response.reasoning_summary_text.done" -> draft.thinking(event.get("text").getAsString());
                case "response.refusal.delta" -> refusal.append(event.get("delta").getAsString());
                case "response.refusal.done" -> throw refused(name, event.get("refusal").getAsString());
                case "response.completed" -> {
                    finished(event.getAsJsonObject("response"), draft);
                    if (!refusal.isEmpty()) {
                        throw refused(name, refusal.toString());
                    }
                    if (draft.text().isEmpty()) {
                        throw noDesign(name, "empty reply");
                    }
                    return draft.text();
                }
                case "response.incomplete" -> {
                    JsonObject response = event.getAsJsonObject("response");
                    finished(response, draft);
                    String reason = string(object(response, "incomplete_details"), "reason");
                    throw reason.equals("content_filter") ? filtered(name) : new BuildException(
                            "The design was too long for " + name + " to finish. Ask for something smaller or simpler.");
                }
                // Handed on in the shape of an HTTP error's body.
                case "response.failed" -> throw errors.explain(0, event.getAsJsonObject("response").toString());
                case "error" -> {
                    JsonObject wrapped = new JsonObject();
                    wrapped.add("error", object(event, "error") != null ? object(event, "error") : event);
                    throw errors.explain(0, wrapped.toString());
                }
                default -> {
                }
            }
            return null;
        });
    }

    private static String body(ModelRequest request, boolean reasoning) {
        JsonObject message = new JsonObject();
        message.addProperty("role", "user");
        message.add("content", content(request));
        JsonArray input = new JsonArray();
        input.add(message);

        JsonObject format = new JsonObject();
        format.addProperty("type", "json_schema");
        format.addProperty("name", "build");
        format.addProperty("strict", true);
        format.add("schema", request.schema());
        JsonObject text = new JsonObject();
        text.add("format", format);

        JsonObject body = new JsonObject();
        body.addProperty("model", Service.id(request.model()));
        body.addProperty("instructions", request.instructions());
        body.add("input", input);
        body.addProperty("store", false);
        body.addProperty("stream", true);
        body.add("text", text);
        if (reasoning) {
            JsonObject summary = new JsonObject();
            summary.addProperty("summary", "auto");
            body.add("reasoning", summary);
        }
        return body.toString();
    }

    private static JsonElement content(ModelRequest request) {
        JsonPrimitive text = new JsonPrimitive(request.input());
        List<byte[]> pictures = request.pictures();
        if (pictures.isEmpty()) {
            return text;
        }
        JsonObject first = new JsonObject();
        first.addProperty("type", "input_text");
        first.add("text", text);
        JsonArray content = new JsonArray();
        content.add(first);
        for (byte[] picture : pictures) {
            JsonObject image = new JsonObject();
            image.addProperty("type", "input_image");
            image.addProperty("image_url", "data:image/png;base64," + Base64.getEncoder().encodeToString(picture));
            image.addProperty("detail", "auto");
            content.add(image);
        }
        return content;
    }

    private static void finished(JsonObject response, ModelStream.Draft draft) {
        JsonObject usage = object(response, "usage");
        draft.finished(usage, "input_tokens", "output_tokens", object(usage, "output_tokens_details"), "reasoning_tokens");
    }

    private static BuildException refused(String name, String why) {
        return new BuildException(name + " declined to design this: " + why);
    }

    static BuildException filtered(String name) {
        return new BuildException((name.equals("ChatGPT") ? "OpenAI" : name) + "'s content filter stopped this. It doesn't say which part, "
                + "so check your description and any reference pictures.");
    }

    private static BuildException noDesign(String name, String why) {
        return new BuildException(name + " didn't produce a design (" + why + "). Try wording it differently.");
    }

    static JsonObject object(JsonObject parent, String field) {
        return parent != null && parent.get(field) instanceof JsonObject object ? object : null;
    }

    static String string(JsonObject parent, String field) {
        if (parent == null || !parent.has(field) || parent.get(field).isJsonNull()) {
            return "";
        }
        JsonElement value = parent.get(field);
        return value.isJsonPrimitive() ? value.getAsString() : value.toString();
    }
}
