package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.stevanoac.builder.ai.Service;
import dev.stevanoac.builder.ai.request.DesignRequest;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KeyProviderTest {

    private record Reply(int status, String body) {}

    private record Asked(String path, Map<String, List<String>> headers, String body) {
        String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).map(e -> e.getValue().getFirst())
                    .findFirst().orElse(null);
        }
    }

    private static final String[] CLAUDE = {
            "{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":25,\"output_tokens\":1}}}",
            "{\"type\":\"ping\"}",
            "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"Planning \"}}",
            "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"walls\"}}",
            "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"x\"}}",
            "{\"type\":\"content_block_stop\",\"index\":0}",
            "{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"{\"}}",
            "{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"}\"}}",
            "{\"type\":\"content_block_stop\",\"index\":1}",
            "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":15}}",
            "{\"type\":\"message_stop\"}"};

    private final Deque<Reply> replies = new ArrayDeque<>();
    private final List<Asked> asked = new ArrayList<>();
    private final List<String> log = new ArrayList<>();
    private final ModelStream stream = new ModelStream(Duration.ofSeconds(5), Duration.ofSeconds(5));
    private String key = "secret-key";
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            asked.add(new Asked(exchange.getRequestURI().toString(), Map.copyOf(exchange.getRequestHeaders()),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            Reply reply = replies.remove();
            exchange.sendResponseHeaders(reply.status, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply.body.getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        stream.close();
        server.stop(0);
    }

    private KeyProvider provider(Service service) {
        return new KeyProvider(service, "name", stream, () -> key, "http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void events(String... data) {
        replies.add(new Reply(200, "event: x\ndata: " + String.join("\n\nevent: x\ndata: ", data) + "\n\n"));
    }

    private String design(Service service, String model) throws Exception {
        return provider(service).design(new DesignRequest(model, "a hut", 10, 200, Map.of(), null,
                List.of(new DesignRequest.Reference("a", List.of(new byte[]{1, 2})))), log::add);
    }

    private BuildException failure(Service service, String model) {
        return assertThrows(BuildException.class, () -> design(service, model));
    }

    @Test
    void asksClaude() throws Exception {
        events(CLAUDE);
        assertEquals("{}", design(Service.ANTHROPIC, "claude-opus-5-6"));

        Asked sent = asked.getFirst();
        assertEquals("/messages", sent.path);
        assertEquals("secret-key", sent.header("x-api-key"));
        assertNull(sent.header("Authorization"));
        assertEquals("2026-10-21", sent.header("anthropic-version"));
        JsonObject body = JsonParser.parseString(sent.body).getAsJsonObject();
        assertEquals("claude-opus-5-6", body.get("model").getAsString());
        assertTrue(body.get("stream").getAsBoolean());
        assertEquals("json_schema", body.getAsJsonObject("output_config").getAsJsonObject("format").get("type").getAsString());
        assertEquals("{\"type\":\"adaptive\",\"display\":\"summarized\"}", body.get("thinking").toString());
        assertEquals("{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"data\":\"AQI=\",\"media_type\":\"image/png\"}}",
                body.getAsJsonArray("messages").get(0).getAsJsonObject().getAsJsonArray("content").get(1).toString());
        assertTrue(log.contains("Thinking: Planning walls"), log.toString());
        assertTrue(log.getLast().contains("25 in, 15 out"), log.toString());
        assertTrue(log.stream().noneMatch(line -> line.contains("secret")));
    }

    @Test
    void sendsOpenCodeToTheRightAddress() throws Exception {
        events(CLAUDE);
        design(Service.OPENCODE, "opencode/claude-opus-5-6");
        events("{\"type\":\"response.output_text.delta\",\"delta\":\"{}\"}", "{\"type\":\"response.completed\",\"response\":{}}");
        assertEquals("{}", design(Service.OPENCODE, "opencode/gpt-6.2-astra"));

        assertEquals("/anthropic/v1/messages", asked.getFirst().path);
        assertEquals("/openai/v1/responses", asked.getLast().path);
        assertEquals("claude-opus-5-6", JsonParser.parseString(asked.getFirst().body).getAsJsonObject().get("model").getAsString());
        assertEquals("gpt-6.2-astra", JsonParser.parseString(asked.getLast().body).getAsJsonObject().get("model").getAsString());
        assertTrue(asked.stream().allMatch(one -> one.header("Authorization").equals("Bearer secret-key")));
    }

    @Test
    void asksOpenAiAgainWithoutReasoning() throws Exception {
        replies.add(new Reply(400, "{\"error\":{\"message\":\"no\",\"param\":\"reasoning.summary\"}}"));
        events("{\"type\":\"response.output_text.delta\",\"delta\":\"{}\"}", "{\"type\":\"response.completed\",\"response\":{}}");
        assertEquals("{}", design(Service.OPENAI, "openai/gpt-6.2-astra"));
        assertEquals("/responses", asked.getLast().path);
        assertFalse(asked.getLast().body.contains("\"reasoning\""));
    }

    @Test
    void listsOnlyModelsThatCanDesign() throws Exception {
        String list = "{\"data\":[{\"id\":\"gpt-6.2-astra\"},{\"id\":\"gpt-5.4-mini\"},{\"id\":\"gpt-5.4-mini-2026-03-01\"},{\"id\":\"gpt-5-codex\"},"
                + "{\"id\":\"gpt-6-luna-decision\"},{\"id\":\"gpt-image-2\"},{\"id\":\"gpt-4o\"},{\"id\":\"whisper-1\"},{\"id\":\"glm-5.3\"},"
                + "{\"id\":\"claude-opus-5-6\"},{\"id\":\"claude-fable-5\"},{\"id\":\"claude-opus-4-6\"},{\"id\":\"claude-haiku-4-5-20251001\"}]}";
        for (Service service : List.of(Service.OPENCODE, Service.ANTHROPIC)) {
            replies.add(new Reply(200, list));
            KeyProvider provider = provider(service);
            provider.fetchModels();
            assertEquals(List.of("gpt-6.2-astra", "gpt-5.4-mini", "claude-opus-5-6", "claude-fable-5", "claude-opus-4-6").stream()
                    .map(id -> service.prefix() + id).toList(), provider.models());
            key = "";
            provider.fetchModels();
            assertEquals(List.of(), provider.models());
            key = "secret-key";
        }
        assertEquals(List.of("/v1/models", "/models?limit=1000"), asked.stream().map(Asked::path).toList());
    }

    @Test
    void explainsErrors() {
        record Case(int status, String error, String expected, boolean retry) {}
        for (Case one : List.of(
                new Case(401, "\"type\":\"authentication_error\",\"message\":\"secret-key is wrong\"", "Anthropic rejected your API key", false),
                new Case(401, "\"type\":\"CreditsError\",\"message\":\"x\"", "no credit left", false),
                new Case(400, "\"type\":\"invalid_request_error\",\"message\":\"Your credit balance is too low\"", "no credit left", false),
                new Case(429, "\"code\":\"insufficient_quota\",\"message\":\"x\"", "no credit left", false),
                new Case(429, "\"type\":\"rate_limit_error\",\"message\":\"x\"", "limit", false),
                new Case(529, "\"type\":\"overloaded_error\",\"message\":\"x\"", "overloaded", true),
                new Case(400, "\"type\":\"invalid_request_error\",\"message\":\"bad secret-key\"", "bad (hidden)", false))) {
            replies.add(new Reply(one.status, "{\"error\":{" + one.error + "}}"));
            BuildException e = failure(Service.ANTHROPIC, "claude-opus-5-6");
            assertTrue(e.getMessage().contains(one.expected), e.getMessage());
            assertFalse(e.getMessage().contains("secret-key"), e.getMessage());
            assertEquals(one.retry, e instanceof UnavailableException unavailable && unavailable.retry, one.toString());
        }
        events("{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}");
        assertTrue(((UnavailableException) failure(Service.ANTHROPIC, "claude-opus-5-6")).retry);
    }

    @Test
    void explainsWhyClaudeStopped() {
        for (Map.Entry<String, String> stop : Map.of("refusal", "declined", "max_tokens", "too long",
                "schema_enforcement_failed", "format", "end_turn", "didn't produce").entrySet()) {
            events("{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"" + stop.getKey() + "\"}}", "{\"type\":\"message_stop\"}");
            String message = failure(Service.ANTHROPIC, "claude-opus-5-6").getMessage();
            assertTrue(message.contains(stop.getValue()), message);
        }
    }

    @Test
    void asksForAMissingKeyBeforeSending() {
        key = " ";
        assertTrue(assertThrows(BuildException.class, () -> provider(Service.OPENAI).ready()).getMessage().contains("OpenAI API key"));
        assertTrue(failure(Service.OPENAI, "openai/gpt-6.2-astra").getMessage().contains("keys.yml"));
        assertTrue(asked.isEmpty());
    }

    @Test
    void tellsServicesApart() {
        assertEquals(List.of(Service.GEMINI, Service.ANTHROPIC, Service.CHATGPT, Service.OPENAI, Service.OPENCODE, Service.OPENCODE),
                List.of("gemini-3.8-flash", "claude-opus-5-6", "gpt-6.2-astra", "openai/gpt-6.2-astra", "opencode/gpt-6.2-astra", "opencode/claude-opus-5-6")
                        .stream().map(Service::of).toList());
        assertEquals("gpt-6.2-astra", Service.id("openai/gpt-6.2-astra"));
        assertEquals("gpt-6.2-astra", Service.id("gpt-6.2-astra"));
    }
}
