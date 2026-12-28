package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.Service;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;

import java.net.http.HttpRequest;
import java.util.Base64;

/** Anthropic's Messages API: https://platform.claude.com/docs/en/api/messages */
final class Claude {

    static final String VERSION = "2026-10-21";
    /** Thinking counts too. Every model that can be picked allows at least this much. */
    private static final int MAX_TOKENS = 64_000;

    private Claude() {
    }

    /** {@code post} has the address and the key. */
    static String design(ModelStream stream, String name, HttpRequest.Builder post, ModelStream.Errors errors, ModelRequest request,
                         Progress log) throws BuildException, InterruptedException {
        post.header("Content-Type", "application/json").header("anthropic-version", VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(body(request)));
        ModelStream.Draft draft = new ModelStream.Draft(name, request, log);
        StringBuilder thinking = new StringBuilder();
        JsonObject usage = new JsonObject();
        String[] stopped = {""};
        return stream.stream(name, post, errors, log, event -> {
            switch (event.get("type").getAsString()) {
                case "message_start" -> count(event.getAsJsonObject("message"), usage);
                case "content_block_delta" -> {
                    JsonObject delta = event.getAsJsonObject("delta");
                    switch (delta.get("type").getAsString()) {
                        case "text_delta" -> draft.append(delta.get("text").getAsString());
                        case "thinking_delta" -> thinking.append(delta.get("thinking").getAsString());
                        default -> {
                        }
                    }
                }
                case "content_block_stop" -> {
                    if (!thinking.isEmpty()) {
                        draft.thinking(thinking.toString());
                        thinking.setLength(0);
                    }
                }
                case "message_delta" -> {
                    count(event, usage);
                    stopped[0] = Responses.string(event.getAsJsonObject("delta"), "stop_reason");
                }
                case "message_stop" -> {
                    draft.finished(usage.isEmpty() ? null : usage, "input_tokens", "output_tokens",
                            Responses.object(usage, "output_tokens_details"), "thinking_tokens");
                    return finish(name, stopped[0], draft.text());
                }
                case "error" -> {
                    // Has the same shape as the body of an HTTP error.
                    throw errors.explain(0, event.toString());
                }
                default -> {
                }
            }
            return null;
        });
    }

    /** The counts are running totals, and a later event may leave some out. */
    private static void count(JsonObject from, JsonObject usage) {
        JsonObject counts = Responses.object(from, "usage");
        if (counts != null) {
            counts.asMap().forEach(usage::add);
        }
    }

    private static String finish(String name, String stopped, String design) throws BuildException {
        return switch (stopped) {
            case "refusal" -> throw new BuildException(name + " declined to design this. Try wording it differently.");
            case "max_tokens", "model_context_window_exceeded" -> throw new BuildException(
                    "The design was too long for " + name + " to finish. Ask for something smaller or simpler.");
            case "schema_enforcement_failed" -> throw new BuildException(name + " didn't stick to the format of a design. Try again.");
            default -> {
                if (design.isEmpty()) {
                    throw new BuildException(name + " didn't produce a design (" + stopped + "). Try wording it differently.");
                }
                yield design;
            }
        };
    }

    private static String body(ModelRequest request) {
        JsonArray content = new JsonArray();
        content.add(part("text", "text", request.input()));
        for (byte[] picture : request.pictures()) {
            JsonObject source = part("base64", "data", Base64.getEncoder().encodeToString(picture));
            source.addProperty("media_type", "image/png");
            JsonObject image = new JsonObject();
            image.addProperty("type", "image");
            image.add("source", source);
            content.add(image);
        }
        JsonObject message = new JsonObject();
        message.addProperty("role", "user");
        message.add("content", content);
        JsonArray messages = new JsonArray();
        messages.add(message);

        JsonObject format = new JsonObject();
        format.addProperty("type", "json_schema");
        format.add("schema", request.schema());
        JsonObject output = new JsonObject();
        output.add("format", format);

        JsonObject body = new JsonObject();
        body.addProperty("model", Service.id(request.model()));
        body.addProperty("max_tokens", MAX_TOKENS);
        body.addProperty("system", request.instructions());
        body.add("messages", messages);
        // Without "summarized" the thoughts arrive empty.
        body.add("thinking", part("adaptive", "display", "summarized"));
        body.add("output_config", output);
        body.addProperty("stream", true);
        return body.toString();
    }

    private static JsonObject part(String type, String field, String value) {
        JsonObject part = new JsonObject();
        part.addProperty("type", type);
        part.addProperty(field, value);
        return part;
    }
}
