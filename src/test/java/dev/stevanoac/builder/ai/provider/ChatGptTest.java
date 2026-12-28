package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.stevanoac.builder.ai.request.DescribeRequest;
import dev.stevanoac.builder.ai.request.DesignRequest;
import dev.stevanoac.builder.ai.request.Prompt;
import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(8)
class ChatGptTest {

    private record Reply(int status, String body) {
    }

    private static final DesignRequest REQUEST = new DesignRequest("gpt", "a hut", 10, 200, Map.of());
    private static final String COMPLETED = "{\"type\":\"response.completed\",\"response\":{\"status\":\"completed\","
            + "\"usage\":{\"input_tokens\":1,\"output_tokens\":2,\"output_tokens_details\":{\"reasoning_tokens\":3}}}}";

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private final ModelStream stream = new ModelStream(Duration.ofSeconds(5), Duration.ofSeconds(5));
    private volatile boolean signedIn = true;
    private HttpServer server;
    private ChatGpt chatGpt;

    private final Tokens tokens = new Tokens() {
        @Override
        public boolean signedIn() {
            return signedIn;
        }

        @Override
        public String accessToken() {
            return "secret-old";
        }

        @Override
        public String replace(String rejected) {
            assertEquals("secret-old", rejected);
            return "secret-new";
        }
    };

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            Reply reply = replies.remove();
            exchange.sendResponseHeaders(reply.status, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply.body.getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        chatGpt = new ChatGpt(stream, tokens, URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1"));
    }

    @AfterEach
    void stop() {
        stream.close();
        server.stop(0);
    }

    private void reply(int status, String body) {
        replies.add(new Reply(status, body));
    }

    private void events(String... data) {
        StringBuilder events = new StringBuilder();
        for (String line : data) {
            events.append("data: ").append(line).append("\n\n");
        }
        reply(200, events.toString());
    }

    private static String delta(String type, String text) {
        return "{\"type\":\"response." + type + ".delta\",\"delta\":\"" + text + "\"}";
    }

    private BuildException failure() {
        return assertThrows(BuildException.class, () -> chatGpt.design(REQUEST, log::add));
    }

    private static boolean retry(BuildException e) {
        return ((UnavailableException) e).retry;
    }

    @Test
    void explainsTheContentFilter() {
        events("{\"type\":\"response.incomplete\",\"response\":{\"incomplete_details\":{\"reason\":\"content_filter\"}}}");
        assertTrue(failure().getMessage().contains("content filter"));
    }

    @Test
    void asksToSignInBeforeSending() {
        signedIn = false;
        assertTrue(assertThrows(BuildException.class, () -> chatGpt.ready()).getMessage().contains("/builder login"));
        assertTrue(bodies.isEmpty());
    }

    @Test
    void sendsAStrictRequestAndJoinsTheText() throws Exception {
        events("{\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"**Plan\"}",
                "{\"type\":\"response.reasoning_summary_text.done\",\"text\":\"**Planning walls**\\nmore\"}",
                delta("output_text", "{"),
                "{\"type\":\"something.new\"}",
                delta("output_text", "}"),
                COMPLETED);

        assertEquals("{}", chatGpt.design(REQUEST, log::add));

        JsonObject sent = JsonParser.parseString(bodies.getFirst()).getAsJsonObject();
        assertEquals("gpt", sent.get("model").getAsString());
        assertEquals("a hut", sent.getAsJsonArray("input").get(0).getAsJsonObject().get("content").getAsString());
        assertFalse(sent.get("store").getAsBoolean());
        assertTrue(sent.get("stream").getAsBoolean());
        assertEquals("{\"summary\":\"auto\"}", sent.get("reasoning").toString());
        JsonObject format = sent.getAsJsonObject("text").getAsJsonObject("format");
        assertTrue(format.get("strict").getAsBoolean());
        assertEquals("build", format.get("name").getAsString());
        JsonObject schema = format.getAsJsonObject("schema");
        assertFalse(schema.get("additionalProperties").getAsBoolean());
        assertFalse(schema.getAsJsonObject("properties").getAsJsonObject("parts").getAsJsonObject("items")
                .get("additionalProperties").getAsBoolean());
        assertFalse(sent.has("temperature"));
        assertFalse(sent.has("max_output_tokens"));
        assertEquals("Bearer secret-old", authorizations.getFirst());
        assertEquals(1, log.stream().filter("Thinking: Planning walls"::equals).count(), log.toString());
        assertTrue(log.getLast().contains("1 in, 2 out, 3 thinking"), log.toString());
        assertTrue(log.stream().noneMatch(line -> line.contains("secret")));
    }

    @Test
    void sendsPicturesAfterTheText() throws Exception {
        byte[] one = {(byte) 0x89, 'P', 'N', 'G', 0};
        byte[] two = {-1, -2};
        DesignRequest revised = new DesignRequest("gpt", "a hut", 10, 200, Map.of(),
                new DesignRequest.Revision("{}", "", List.of(one, two)), List.of());
        DesignRequest styled = new DesignRequest("gpt", "a hut", 10, 200, Map.of(), null,
                List.of(new DesignRequest.Reference("a", List.of(one)), new DesignRequest.Reference("b", List.of(two))));

        for (DesignRequest request : List.of(revised, styled)) {
            events(delta("output_text", "{}"), COMPLETED);
            chatGpt.design(request, log::add);

            JsonArray content = JsonParser.parseString(bodies.getLast()).getAsJsonObject().getAsJsonArray("input")
                    .get(0).getAsJsonObject().getAsJsonArray("content");
            assertEquals(3, content.size());
            JsonObject text = content.get(0).getAsJsonObject();
            assertEquals(Set.of("type", "text"), text.keySet());
            assertEquals("input_text", text.get("type").getAsString());
            assertEquals(Prompt.input(request), text.get("text").getAsString());
            for (int i = 0; i < 2; i++) {
                JsonObject image = content.get(i + 1).getAsJsonObject();
                assertEquals(Set.of("type", "image_url", "detail"), image.keySet());
                assertEquals("input_image", image.get("type").getAsString());
                assertEquals("auto", image.get("detail").getAsString());
                String url = image.get("image_url").getAsString();
                assertTrue(url.startsWith("data:image/png;base64,"), url);
                assertArrayEquals(i == 0 ? one : two, Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1)));
            }
        }
    }

    @Test
    void sendsADescribeRequest() throws Exception {
        events(delta("output_text", "{}"), COMPLETED);
        SavedObject object = new SavedObject(1, 1, 1, List.of(new SavedObject.Cell(0, 0, 0, "stone")));
        DescribeRequest request = new DescribeRequest("gpt", List.of(
                new DescribeRequest.Item("a", object, List.of(new byte[] {1}, new byte[] {2})),
                new DescribeRequest.Item("b", object, List.of(new byte[] {3}))));

        chatGpt.design(request, log::add);

        JsonObject sent = JsonParser.parseString(bodies.getFirst()).getAsJsonObject();
        assertEquals(request.instructions(), sent.get("instructions").getAsString());
        JsonArray content = sent.getAsJsonArray("input").get(0).getAsJsonObject().getAsJsonArray("content");
        assertEquals(request.input(), content.get(0).getAsJsonObject().get("text").getAsString());
        assertEquals(4, content.size());
        for (int i = 1; i <= 3; i++) {
            String url = content.get(i).getAsJsonObject().get("image_url").getAsString();
            assertArrayEquals(new byte[] {(byte) i}, Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1)));
        }
        JsonObject schema = sent.getAsJsonObject("text").getAsJsonObject("format").getAsJsonObject("schema");
        assertEquals(request.schema(), schema);
        assertFalse(schema.get("additionalProperties").getAsBoolean());
        assertFalse(schema.getAsJsonObject("properties").getAsJsonObject("descriptions").getAsJsonObject("items")
                .get("additionalProperties").getAsBoolean());
    }

    @Test
    void refreshesTheTokenOnceAfter401() throws Exception {
        reply(401, "{\"detail\":\"expired\"}");
        events(delta("output_text", "{}"), COMPLETED);
        assertEquals("{}", chatGpt.design(REQUEST, log::add));
        assertEquals(List.of("Bearer secret-old", "Bearer secret-new"), authorizations);

        reply(401, "");
        reply(401, "");
        assertFalse(failure() instanceof UnavailableException);
        assertEquals(4, authorizations.size());
    }

    @Test
    void resendsWithoutReasoningWhenSummariesAreRefused() throws Exception {
        reply(400, "{\"error\":{\"message\":\"unsupported\",\"param\":\"reasoning.summary\"}}");
        events(delta("output_text", "{}"), COMPLETED);

        assertEquals("{}", chatGpt.design(REQUEST, log::add));
        assertFalse(JsonParser.parseString(bodies.getLast()).getAsJsonObject().has("reasoning"));
    }

    @Test
    void explainsLimitsAndOtherErrors() {
        String code = "subscription_sharing_usage_limit_exceeded";
        reply(429, "{\"error\":{\"code\":\"" + code + "\",\"message\":\"no\"}}");
        BuildException limit = failure();
        assertTrue(limit.getMessage().contains("settings/usage"));
        assertFalse(retry(limit));

        events(delta("output_text", "{"),
                "{\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"" + code + "\",\"message\":\"no\"}}}");
        assertFalse(retry(failure()));

        reply(503, "{\"detail\":\"routing\"}");
        assertTrue(retry(failure()));
        events("{\"type\":\"error\",\"code\":\"server_error\",\"message\":\"boom\",\"param\":null}");
        assertTrue(retry(failure()));

        reply(403, "{\"error\":{\"code\":\"subscription_sharing_user_not_eligible\",\"message\":\"no\"}}");
        assertTrue(failure().getMessage().contains("can't share"));
        reply(403, "{\"detail\":\"region\"}");
        assertTrue(failure().getMessage().contains("(HTTP 403): region"));
    }

    @Test
    void explainsUnfinishedReplies() {
        events(delta("refusal", "No."), "{\"type\":\"response.refusal.done\",\"refusal\":\"No.\"}", COMPLETED);
        assertTrue(failure().getMessage().contains("declined to design this: No."));

        events(delta("output_text", "{"), "{\"type\":\"response.incomplete\",\"response\":"
                + "{\"incomplete_details\":{\"reason\":\"max_output_tokens\"}}}");
        assertTrue(failure().getMessage().contains("too long"));

        events(COMPLETED);
        assertTrue(failure().getMessage().contains("didn't produce"));

        events(delta("output_text", "{"));
        BuildException closed = failure();
        assertTrue(closed.getMessage().contains("closed before"));
        assertTrue(retry(closed));
    }

    @Test
    void listsOnlyVisibleModels() throws Exception {
        assertEquals(List.of(), chatGpt.models());
        reply(200, "{\"models\":[{\"slug\":\"b\",\"visibility\":\"list\"},{\"slug\":\"x\",\"visibility\":\"hide\"},"
                + "{\"slug\":\"a\",\"visibility\":\"list\"}]}");

        chatGpt.fetchModels();
        assertEquals(List.of("b", "a"), chatGpt.models());
        assertEquals(List.of("b", "a"), chatGpt.models());

        signedIn = false;
        chatGpt.fetchModels();
        assertEquals(List.of(), chatGpt.models());
        assertEquals(List.of(), chatGpt.models());
    }
}
