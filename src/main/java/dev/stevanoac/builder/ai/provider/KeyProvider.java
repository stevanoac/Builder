package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.Service;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** OpenAI, Anthropic or OpenCode, paid for with the owner's API key. */
public final class KeyProvider implements Provider {

    /** Chat models from GPT-5 on. Leaves out the ones for sound, pictures, code and so on, and dated copies. */
    private static final Pattern GPT = Pattern.compile("gpt-([5-9]|\\d\\d)(\\.\\d+)?(-(astra|sol|luna|terra|pro|mini|nano))*");
    /** Leaves out the 4.5 models and older. They can't decide for themselves how long to think. */
    private static final Pattern CLAUDE = Pattern.compile("claude-(fable|mythos|opus|sonnet|haiku)-([5-9]|\\d\\d|4-[6-9])(-\\d{1,2})?");

    private final Service service;
    private final String keyName;
    private final ModelStream stream;
    private final Gemini.Key key;
    private final String base;
    private volatile List<String> models = List.of();

    /** {@code keyName} is what the key is called in keys.yml. */
    public KeyProvider(Service service, String keyName, ModelStream stream, Gemini.Key key) {
        this(service, keyName, stream, key, switch (service) {
            case OPENAI -> "https://api.openai.com/v1";
            case ANTHROPIC -> "https://api.anthropic.com/v1";
            case OPENCODE -> "https://opencode.ai/inference";
            default -> throw new IllegalArgumentException(service + " doesn't use a paid key");
        });
    }

    KeyProvider(Service service, String keyName, ModelStream stream, Gemini.Key key, String base) {
        this.service = service;
        this.keyName = keyName;
        this.stream = stream;
        this.key = key;
        this.base = base;
    }

    @Override
    public void ready() throws BuildException {
        apiKey();
    }

    private String apiKey() throws BuildException {
        String apiKey = key.get();
        if (apiKey == null || apiKey.isBlank()) {
            throw new BuildException("Add your " + service.title + " API key to plugins/Builder/keys.yml first, on a line that starts with "
                    + keyName + ":");
        }
        return apiKey.strip();
    }

    @Override
    public List<String> models() {
        return models;
    }

    @Override
    public void fetchModels() throws BuildException, IOException, InterruptedException {
        String apiKey = key.get();
        if (apiKey == null || apiKey.isBlank()) {
            models = List.of();
            return;
        }
        apiKey = apiKey.strip();
        String path = service == Service.OPENCODE ? "/v1/models" : service == Service.ANTHROPIC ? "/models?limit=1000" : "/models";
        HttpRequest.Builder get = authorized(path, apiKey);
        if (service == Service.ANTHROPIC) {
            get.header("anthropic-version", Claude.VERSION);
        }
        String body = stream.get(service.title, get, errors(apiKey));
        List<String> found = new ArrayList<>();
        try {
            for (JsonElement model : JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("data")) {
                String id = model.getAsJsonObject().get("id").getAsString();
                if (GPT.matcher(id).matches() || CLAUDE.matcher(id).matches()) {
                    found.add(service.prefix() + id);
                }
            }
        } catch (RuntimeException e) {
            throw new BuildException(service.title + " sent back an unreadable model list. Try again.");
        }
        models = List.copyOf(found);
    }

    @Override
    public void test() throws BuildException, IOException, InterruptedException {
        ready();
        fetchModels();
    }

    @Override
    public boolean testChecksKey() {
        // OpenCode shows its model list to anyone.
        return service != Service.OPENCODE;
    }

    @Override
    public String design(ModelRequest request, Progress log) throws BuildException, InterruptedException {
        String apiKey = apiKey();
        boolean claude = Service.id(request.model()).startsWith("claude");
        boolean openCode = service == Service.OPENCODE;
        if (claude) {
            return Claude.design(stream, service.title, authorized(openCode ? "/anthropic/v1/messages" : "/messages", apiKey),
                    errors(apiKey), request, log);
        }
        String path = openCode ? "/openai/v1/responses" : "/responses";
        return Responses.design(stream, service.title, () -> authorized(path, apiKey), errors(apiKey), request, log);
    }

    private HttpRequest.Builder authorized(String path, String apiKey) throws BuildException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path));
        try {
            return service == Service.ANTHROPIC ? request.header("x-api-key", apiKey) : request.header("Authorization", "Bearer " + apiKey);
        } catch (IllegalArgumentException e) {
            // The exception's own message would repeat the key.
            throw new BuildException("Your " + service.title + " API key has characters that aren't allowed. Check keys.yml.");
        }
    }

    private ModelStream.Errors errors(String apiKey) {
        return (status, body) -> explain(status, body, apiKey);
    }

    /** {@code status} is 0 for an error that arrived inside the stream. */
    private BuildException explain(int status, String body, String apiKey) {
        String name = service.title;
        JsonObject error = null;
        try {
            error = Responses.object(JsonParser.parseString(body).getAsJsonObject(), "error");
        } catch (RuntimeException ignored) {
            // Not JSON; the status code is all we have.
        }
        String code = Responses.string(error, "code") + " " + Responses.string(error, "type");
        String message = Responses.string(error, "message");
        String what = status != 0 ? "HTTP " + status : code.strip();
        // Before the others, because each service sends its own status for this.
        if (status == 402 || code.contains("insufficient_quota") || code.contains("billing_error") || code.contains("CreditsError")
                || message.toLowerCase().contains("credit balance")) {
            return new UnavailableException("Your " + name + " account has no credit left. Add some at " + service.usagePage + ".", false);
        }
        if (status == 401 || code.contains("invalid_api_key") || code.contains("authentication_error")) {
            return new BuildException(name + " rejected your API key. Check keys.yml.");
        }
        if (status == 429 || code.contains("rate_limit")) {
            return new UnavailableException("You've hit " + name + "'s limit. Wait a minute and try again, or check " + service.usagePage + ".", false);
        }
        if (status >= 500 || code.contains("overloaded") || code.contains("server_error") || code.contains("api_error")) {
            return new UnavailableException(name + " is overloaded or down right now (" + what + ").", true);
        }
        if (code.contains("content_filter") || code.contains("content_policy_violation")) {
            return Responses.filtered(name);
        }
        return new Responses.Rejected(name + " refused the request (" + what + "): "
                + (message.isEmpty() ? "no details given" : message.replace(apiKey, "(hidden)")), status, Responses.string(error, "param"));
    }
}
