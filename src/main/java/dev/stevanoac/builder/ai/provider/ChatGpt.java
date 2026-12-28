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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Asks ChatGPT for a design, on the signed-in player's plan. API: https://developers.openai.com/siwc */
public final class ChatGpt implements Provider {

    private static final URI BASE = URI.create("https://api.openai.com/v1");

    private final ModelStream stream;
    private final Tokens tokens;
    private final URI base;
    private volatile List<String> models = List.of();

    public ChatGpt(ModelStream stream, Tokens tokens) {
        this(stream, tokens, BASE);
    }

    ChatGpt(ModelStream stream, Tokens tokens, URI base) {
        this.stream = stream;
        this.tokens = tokens;
        this.base = base;
    }

    /** The last fetched list. Empty until the first fetch. */
    public List<String> models() {
        return models;
    }

    public List<String> fetchModels() throws BuildException, IOException, InterruptedException {
        if (!tokens.signedIn()) {
            return models = List.of();
        }
        String token = tokens.accessToken();
        String body;
        try {
            body = getModels(token);
        } catch (Rejected e) {
            if (e.status != 401) {
                throw e.explained();
            }
            try {
                body = getModels(tokens.replace(token));
            } catch (Rejected again) {
                throw again.explained();
            }
        }
        List<String> slugs = new ArrayList<>();
        try {
            for (JsonElement element : JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("models")) {
                JsonObject model = element.getAsJsonObject();
                if (model.has("visibility") && model.get("visibility").getAsString().equals("list")) {
                    slugs.add(model.get("slug").getAsString());
                }
            }
        } catch (RuntimeException e) {
            throw new BuildException("ChatGPT sent back an unreadable model list. Try again.");
        }
        return models = List.copyOf(slugs);
    }

    private String getModels(String token) throws BuildException, IOException, InterruptedException {
        return stream.get("ChatGPT", authorized("/models", token), Rejected::new);
    }

    @Override
    public void ready() throws BuildException {
        if (!tokens.signedIn()) {
            throw new BuildException(ChatGptLogin.NOT_SIGNED_IN);
        }
    }

    @Override
    public void test() throws BuildException, IOException, InterruptedException {
        ready();
        fetchModels();
    }

    @Override
    public String design(ModelRequest request, Progress log) throws BuildException, InterruptedException {
        try {
            String token = tokens.accessToken();
            boolean refreshed = false;
            boolean reasoning = true;
            while (true) {
                try {
                    return attempt(request, token, reasoning, log);
                } catch (Rejected e) {
                    if (e.status == 401 && !refreshed) {
                        token = tokens.replace(token);
                        refreshed = true;
                    } else if (e.status == 400 && reasoning && e.param.startsWith("reasoning")) {
                        reasoning = false;
                    } else {
                        throw e.explained();
                    }
                }
            }
        } catch (IOException e) {
            throw ModelStream.unreachable("ChatGPT", e);
        }
    }

    private HttpRequest.Builder authorized(String path, String token) {
        return HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", "Bearer " + token);
    }

    private String attempt(ModelRequest request, String token, boolean reasoning, Progress log)
            throws BuildException, InterruptedException {
        HttpRequest.Builder post = authorized("/responses", token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body(request, reasoning)));
        ModelStream.Draft draft = new ModelStream.Draft("ChatGPT", request, log);
        StringBuilder refusal = new StringBuilder();
        return stream.stream("ChatGPT", post, Rejected::new, log, event -> {
            switch (event.get("type").getAsString()) {
                case "response.output_text.delta" -> draft.append(event.get("delta").getAsString());
                case "response.reasoning_summary_text.done" -> draft.thinking(event.get("text").getAsString());
                case "response.refusal.delta" -> refusal.append(event.get("delta").getAsString());
                case "response.refusal.done" -> throw refused(event.get("refusal").getAsString());
                case "response.completed" -> {
                    finished(event.getAsJsonObject("response"), draft);
                    if (!refusal.isEmpty()) {
                        throw refused(refusal.toString());
                    }
                    if (draft.text().isEmpty()) {
                        throw noDesign("empty reply");
                    }
                    return draft.text();
                }
                case "response.incomplete" -> {
                    JsonObject response = event.getAsJsonObject("response");
                    finished(response, draft);
                    String reason = string(object(response, "incomplete_details"), "reason");
                    throw reason.equals("content_filter") ? filtered() : new BuildException(
                            "The design was too long for ChatGPT to finish. Ask for something smaller or simpler.");
                }
                case "response.failed" -> {
                    JsonObject error = object(event.getAsJsonObject("response"), "error");
                    throw explain(0, string(error, "code"), string(error, "message"));
                }
                case "error" -> {
                    JsonObject nested = object(event, "error");
                    JsonObject error = nested != null ? nested : event;
                    throw explain(0, string(error, "code"), string(error, "message"));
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
        body.addProperty("model", request.model());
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

    private static BuildException refused(String why) {
        return new BuildException("ChatGPT declined to design this: " + why);
    }

    private static BuildException filtered() {
        return new BuildException("OpenAI's content filter stopped this. It doesn't say which part, so check your description "
                + "and any reference pictures.");
    }

    private static BuildException noDesign(String why) {
        return new BuildException("ChatGPT didn't produce a design (" + why + "). Try wording it differently.");
    }

    /** {@code status} is 0 for an error that arrived inside the stream. */
    private static BuildException explain(int status, String code, String message) {
        if (status == 429 || code.endsWith("usage_limit_exceeded") || code.equals("rate_limit_exceeded")) {
            return new UnavailableException(
                    "You've reached your ChatGPT plan's limit. Check it at chatgpt.com/settings/usage.", false);
        }
        String what = status != 0 ? "HTTP " + status : code;
        if (status >= 500 || code.endsWith("_unavailable") || code.equals("server_error") || code.contains("overloaded")) {
            return new UnavailableException("ChatGPT is overloaded or down right now (" + what + ").", true);
        }
        if (code.equals("content_filter") || code.equals("content_policy_violation")) {
            return filtered();
        }
        if (code.endsWith("user_not_eligible")) {
            return new BuildException("This ChatGPT account can't share its plan with apps.");
        }
        if (status == 401) {
            return new BuildException("ChatGPT rejected your sign-in. Use /builder login to sign in again.");
        }
        return new BuildException("ChatGPT refused the request (" + what + "): " + message);
    }

    private static JsonObject object(JsonObject parent, String field) {
        return parent != null && parent.get(field) instanceof JsonObject object ? object : null;
    }

    private static String string(JsonObject parent, String field) {
        if (parent == null || !parent.has(field) || parent.get(field).isJsonNull()) {
            return "";
        }
        JsonElement value = parent.get(field);
        return value.isJsonPrimitive() ? value.getAsString() : value.toString();
    }

    /** An HTTP error, kept whole so the caller can decide whether to send the request again. */
    private static final class Rejected extends BuildException {

        final int status;
        final String code;
        final String param;
        private final String detail;

        Rejected(int status, String body) {
            super("ChatGPT refused the request (HTTP " + status + ").");
            JsonObject root = null;
            try {
                root = JsonParser.parseString(body).getAsJsonObject();
            } catch (RuntimeException ignored) {
                // Not JSON; the status code is all we have.
            }
            JsonObject error = object(root, "error");
            String message = error != null ? string(error, "message") : string(root, "detail");
            this.status = status;
            this.code = string(error, "code");
            this.param = string(error, "param");
            this.detail = message.isEmpty() ? "no details given" : message;
        }

        BuildException explained() {
            return explain(status, code, detail);
        }
    }
}
