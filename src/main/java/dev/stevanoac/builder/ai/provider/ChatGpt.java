package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.ArrayList;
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
    @Override
    public List<String> models() {
        return models;
    }

    @Override
    public void fetchModels() throws BuildException, IOException, InterruptedException {
        if (!tokens.signedIn()) {
            models = List.of();
            return;
        }
        String token = tokens.accessToken();
        String body;
        try {
            body = getModels(token);
        } catch (Responses.Rejected e) {
            if (e.status != 401) {
                throw e;
            }
            body = getModels(tokens.replace(token));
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
        models = List.copyOf(slugs);
    }

    private String getModels(String token) throws BuildException, IOException, InterruptedException {
        return stream.get("ChatGPT", authorized("/models", token), ChatGpt::explain);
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
            try {
                return attempt(request, token, log);
            } catch (Responses.Rejected e) {
                if (e.status != 401) {
                    throw e;
                }
                return attempt(request, tokens.replace(token), log);
            }
        } catch (IOException e) {
            throw ModelStream.unreachable("ChatGPT", e);
        }
    }

    private String attempt(ModelRequest request, String token, Progress log) throws BuildException, InterruptedException {
        return Responses.design(stream, "ChatGPT", () -> authorized("/responses", token), ChatGpt::explain, request, log);
    }

    private HttpRequest.Builder authorized(String path, String token) {
        return HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", "Bearer " + token);
    }

    /** {@code status} is 0 for an error that arrived inside the stream. */
    private static BuildException explain(int status, String body) {
        JsonObject root = null;
        try {
            root = JsonParser.parseString(body).getAsJsonObject();
        } catch (RuntimeException ignored) {
            // Not JSON; the status code is all we have.
        }
        JsonObject error = Responses.object(root, "error");
        String code = Responses.string(error, "code");
        String message = error != null ? Responses.string(error, "message") : Responses.string(root, "detail");
        if (status == 429 || code.endsWith("usage_limit_exceeded") || code.equals("rate_limit_exceeded")) {
            return new UnavailableException(
                    "You've reached your ChatGPT plan's limit. Check it at chatgpt.com/settings/usage.", false);
        }
        String what = status != 0 ? "HTTP " + status : code;
        if (status >= 500 || code.endsWith("_unavailable") || code.equals("server_error") || code.contains("overloaded")) {
            return new UnavailableException("ChatGPT is overloaded or down right now (" + what + ").", true);
        }
        if (code.equals("content_filter") || code.equals("content_policy_violation")) {
            return Responses.filtered("ChatGPT");
        }
        if (code.endsWith("user_not_eligible")) {
            return new BuildException("This ChatGPT account can't share its plan with apps.");
        }
        if (status == 401) {
            return new Responses.Rejected("ChatGPT rejected your sign-in. Use /builder login to sign in again.", status, "");
        }
        return new Responses.Rejected("ChatGPT refused the request (" + what + "): " + (message.isEmpty() ? "no details given" : message),
                status, Responses.string(error, "param"));
    }
}
