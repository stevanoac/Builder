package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Asks Gemini for a design. API reference: https://aistudio.google.com/api-reference/interactions */
public final class Gemini implements Provider {

    private static final URI ENDPOINT = URI.create("https://generativelanguage.googleapis.com/v1beta/interactions");

    /** Looks up the API key. */
    @FunctionalInterface
    public interface Key {
        String get() throws BuildException;
    }

    private final ModelStream stream;
    private final Key key;
    private final URI endpoint;

    public Gemini(ModelStream stream, Key key) {
        this(stream, key, ENDPOINT);
    }

    Gemini(ModelStream stream, Key key, URI endpoint) {
        this.stream = stream;
        this.key = key;
        this.endpoint = endpoint;
    }

    @Override
    public void ready() throws BuildException {
        apiKey();
    }

    private String apiKey() throws BuildException {
        String apiKey = key.get();
        if (apiKey == null || apiKey.isBlank()) {
            throw new BuildException("Add your Gemini API key to plugins/Builder/keys.yml first.");
        }
        return apiKey;
    }

    @Override
    public void test() throws BuildException, IOException, InterruptedException {
        stream.get("Gemini", authorized(HttpRequest.newBuilder(endpoint.resolve("models?pageSize=1")), apiKey()), Gemini::explainError);
    }

    private static HttpRequest.Builder authorized(HttpRequest.Builder request, String apiKey) throws BuildException {
        try {
            return request.header("x-goog-api-key", apiKey.strip());
        } catch (IllegalArgumentException e) {
            // The exception's own message would repeat the key.
            throw new BuildException("Your Gemini API key has characters that aren't allowed. Check keys.yml.");
        }
    }

    @Override
    public String design(ModelRequest request, Progress log) throws BuildException, InterruptedException {
        String apiKey = apiKey();
        HttpRequest.Builder post = authorized(HttpRequest.newBuilder(endpoint)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body(request))), apiKey);

        ModelStream.Draft draft = new ModelStream.Draft("Gemini", request, log);
        Set<Integer> thoughts = new HashSet<>();
        return stream.stream("Gemini", post, Gemini::explainError, log, event -> {
            switch (event.get("event_type").getAsString()) {
                case "step.start" -> {
                    if (event.getAsJsonObject("step").get("type").getAsString().equals("thought")) {
                        thoughts.add(event.get("index").getAsInt());
                    }
                }
                case "step.delta" -> {
                    JsonObject delta = event.getAsJsonObject("delta");
                    String type = delta.get("type").getAsString();
                    if (type.equals("thought_summary")) {
                        draft.thinking(delta.getAsJsonObject("content").get("text").getAsString());
                    } else if (type.equals("text") && !thoughts.contains(event.get("index").getAsInt())) {
                        draft.append(delta.get("text").getAsString());
                    }
                }
                case "error" -> {
                    JsonObject error = event.getAsJsonObject("error");
                    throw explainStreamError(error.has("code") ? error.get("code").getAsString() : "",
                            withoutKey(error.get("message").getAsString()));
                }
                case "interaction.completed" -> {
                    return finish(event.getAsJsonObject("interaction"), draft);
                }
                default -> {
                }
            }
            return null;
        });
    }

    private static String body(ModelRequest request) {
        JsonObject schema = request.schema();
        // Only OpenAI's strict mode wants this keyword.
        removeAdditionalProperties(schema);

        JsonObject format = new JsonObject();
        format.addProperty("type", "text");
        format.addProperty("mime_type", "application/json");
        format.add("schema", schema);

        JsonObject config = new JsonObject();
        config.addProperty("thinking_summaries", "auto");

        JsonObject body = new JsonObject();
        body.addProperty("model", request.model());
        body.addProperty("system_instruction", request.instructions());
        body.add("input", input(request));
        body.add("response_format", format);
        body.add("generation_config", config);
        body.addProperty("store", false);
        body.addProperty("stream", true);
        return body.toString();
    }

    private static void removeAdditionalProperties(JsonElement element) {
        if (element instanceof JsonObject object) {
            object.remove("additionalProperties");
            object.asMap().values().forEach(Gemini::removeAdditionalProperties);
        } else if (element instanceof JsonArray array) {
            array.forEach(Gemini::removeAdditionalProperties);
        }
    }

    private static JsonElement input(ModelRequest request) {
        JsonPrimitive text = new JsonPrimitive(request.input());
        List<byte[]> pictures = request.pictures();
        if (pictures.isEmpty()) {
            return text;
        }
        JsonObject first = new JsonObject();
        first.addProperty("type", "text");
        first.add("text", text);
        JsonArray input = new JsonArray();
        input.add(first);
        for (byte[] picture : pictures) {
            JsonObject image = new JsonObject();
            image.addProperty("type", "image");
            image.addProperty("data", Base64.getEncoder().encodeToString(picture));
            image.addProperty("mime_type", "image/png");
            input.add(image);
        }
        return input;
    }

    private static String finish(JsonObject interaction, ModelStream.Draft draft) throws BuildException {
        String status = interaction.get("status").getAsString();
        JsonObject usage = interaction.has("usage") ? interaction.getAsJsonObject("usage") : null;
        draft.finished(usage, "total_input_tokens", "total_output_tokens", usage, "total_thought_tokens");
        if (status.equals("incomplete")) {
            throw new BuildException("The design was too long for Gemini to finish. Ask for something smaller or simpler.");
        }
        if (!status.equals("completed") || draft.text().isEmpty()) {
            throw new BuildException("Gemini didn't produce a design (" + status + "). Try wording it differently.");
        }
        return draft.text();
    }

    private static BuildException explainStreamError(String code, String message) {
        return switch (code) {
            case "rate_limit_exceeded", "quota_exceeded", "too_many_requests" -> explainError(429, "");
            case "safety", "jailbreak", "prohibited_content", "blocklist" -> blocked(code);
            case "service_unavailable", "api_error", "deadline_exceeded", "gateway_timeout" -> overloaded(code);
            default -> new BuildException("Gemini reported an error: " + message);
        };
    }

    /** Gemini names the filter, but never says which part of the request set it off. */
    private static BuildException blocked(String code) {
        String why = switch (code) {
            case "safety" -> "its safety filter found something harmful or explicit";
            case "jailbreak" -> "it looked like an attempt to get around its rules";
            case "prohibited_content" -> "it contains something Google never allows";
            default -> "it contains a word on a blocked list";
        };
        return new BuildException("Gemini blocked this: " + why
                + ". It doesn't say which part, so check your description and any reference pictures.");
    }

    private static BuildException overloaded(String code) {
        return new UnavailableException("Gemini is overloaded or down right now (" + code + ").", true);
    }

    /** Google repeats the key in some errors, such as for a suspended project. */
    private static String withoutKey(String message) {
        return message.replaceAll("(?i)(api[_ ]?key:\\s*)[^'\"\\s]+", "$1(hidden)").replaceAll("AIza[\\w-]+", "(hidden)");
    }

    private static BuildException explainError(int httpStatus, String body) {
        if (httpStatus == 401 || body.contains("API_KEY_INVALID")) {
            return new BuildException("Gemini rejected your API key. Check keys.yml.");
        }
        if (httpStatus == 429) {
            return new UnavailableException(
                    "You've hit Gemini's free limit. Wait a minute and try again. If it keeps happening, the daily limit is used up.",
                    false);
        }
        if (httpStatus >= 500) {
            return overloaded("HTTP " + httpStatus);
        }
        String message = "no details given";
        try {
            var root = JsonParser.parseString(body);
            // Real errors arrive wrapped in an array, although the docs show a plain object.
            JsonObject error = (root.isJsonArray() ? root.getAsJsonArray().get(0) : root).getAsJsonObject();
            error = error.getAsJsonObject("error");
            if (error.has("code") && Set.of("safety", "jailbreak", "prohibited_content", "blocklist")
                    .contains(error.get("code").getAsString())) {
                return blocked(error.get("code").getAsString());
            }
            message = withoutKey(error.get("message").getAsString());
        } catch (RuntimeException ignored) {
            // Not JSON; the status code is all we have.
        }
        return new BuildException("Gemini refused the request (" + httpStatus + "): " + message);
    }
}
