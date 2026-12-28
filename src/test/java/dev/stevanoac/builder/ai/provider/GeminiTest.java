package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.stevanoac.builder.ai.Designer;
import dev.stevanoac.builder.ai.request.DescribeRequest;
import dev.stevanoac.builder.ai.request.DesignRequest;
import dev.stevanoac.builder.ai.request.Prompt;
import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.TooBigException;
import dev.stevanoac.builder.error.UnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(8)
class GeminiTest {

    private static final String COMPLETED = completed("completed");
    private static final DesignRequest REQUEST = new DesignRequest("model", "a hut", 10, 200, Map.of());

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<AutoCloseable> open = new ArrayList<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch stalled = new CountDownLatch(1);
    private final Map<Gemini, ModelStream> streams = new HashMap<>();
    private final Designer designer = new Designer(new Duration[0]);
    private volatile String requestBody;

    @Test
    void testsTheKeyWithoutADesign() throws Exception {
        gemini(200, "{\"models\":[]}", false, Duration.ofSeconds(5), Duration.ofSeconds(5)).test();
        BuildException e = assertThrows(BuildException.class, () -> gemini(400, "[{\"error\":{\"details\":[{\"reason\":\"API_KEY_INVALID\"}]}}]",
                false, Duration.ofSeconds(5), Duration.ofSeconds(5)).test());
        assertEquals("Gemini rejected your API key. Check keys.yml.", e.getMessage());
    }

    @Test
    void neverRepeatsTheKey() throws Exception {
        String message = error(403, "{\"error\":{\"message\":\"Permission denied: Consumer 'api_key:AIzaSecret-1' has been suspended. AIzaSecret-1\"}}");
        assertTrue(message.contains("has been suspended") && !message.contains("Secret"), message);
    }

    @AfterEach
    void cleanUp() throws Exception {
        release.countDown();
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
    }

    private static String completed(String status) {
        return "{\"event_type\":\"interaction.completed\",\"interaction\":{\"status\":\"" + status
                + "\",\"usage\":{\"total_input_tokens\":1,\"total_output_tokens\":2,\"total_thought_tokens\":3}}}";
    }

    private static String text(int index, String text) {
        return "{\"event_type\":\"step.delta\",\"index\":" + index + ",\"delta\":{\"type\":\"text\",\"text\":\"" + text + "\"}}";
    }

    private static String events(String... data) {
        StringBuilder events = new StringBuilder();
        for (String line : data) {
            events.append("event: x\ndata: ").append(line).append("\n\n");
        }
        return events.toString();
    }

    /** Serves one canned reply. With {@code stall}, the response is then left open. */
    private Gemini gemini(int status, String reply, boolean stall, Duration idle, Duration total) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply.getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (stall) {
                    stalled.countDown();
                    release.await();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        ModelStream modelStream = new ModelStream(idle, total);
        Gemini gemini = new Gemini(modelStream, () -> "secret-key",
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"));
        streams.put(gemini, modelStream);
        open.add(designer::close);
        open.add(modelStream::close);
        open.add(() -> server.stop(0));
        return gemini;
    }

    private CompletableFuture<String> design(Gemini gemini, List<String> log) {
        return designer.design(gemini, REQUEST, log::add, log::add);
    }

    private static BuildException exception(CompletableFuture<String> design) {
        ExecutionException e = assertThrows(ExecutionException.class, () -> design.get(5, TimeUnit.SECONDS));
        return assertInstanceOf(BuildException.class, e.getCause());
    }

    private static String failure(CompletableFuture<String> design) {
        return exception(design).getMessage();
    }

    private static boolean retry(BuildException e) {
        return assertInstanceOf(UnavailableException.class, e).retry;
    }

    private BuildException thrown(int status, String reply) throws IOException {
        return exception(design(gemini(status, reply, false, Duration.ofSeconds(5), Duration.ofSeconds(5)), log));
    }

    private String error(int status, String reply) throws IOException {
        return thrown(status, reply).getMessage();
    }

    @Test
    void joinsOnlyTheModelsOutput() throws Exception {
        Gemini gemini = gemini(200, events(
                "{\"event_type\":\"step.start\",\"index\":0,\"step\":{\"type\":\"thought\"}}",
                "{\"event_type\":\"step.delta\",\"index\":0,\"delta\":{\"type\":\"thought_summary\","
                        + "\"content\":{\"type\":\"text\",\"text\":\"\\n**Planning walls**\\nmore\"}}}",
                text(0, "hmm"),
                "{\"event_type\":\"step.start\",\"index\":1,\"step\":{\"type\":\"model_output\"}}",
                text(1, "{"),
                "{\"event_type\":\"something.new\"}",
                text(1, "}"),
                COMPLETED,
                "[DONE]"), false, Duration.ofSeconds(5), Duration.ofSeconds(5));

        assertEquals("{}", design(gemini, log).get(5, TimeUnit.SECONDS));

        JsonObject sent = JsonParser.parseString(requestBody).getAsJsonObject();
        assertTrue(sent.get("stream").getAsBoolean());
        assertTrue(!requestBody.contains("additionalProperties"));
        assertTrue(log.contains("Thinking: Planning walls"), log.toString());
        assertTrue(log.getLast().contains("3 thinking"), log.toString());
        assertTrue(log.stream().noneMatch(line -> line.contains("secret-key")));
    }

    @Test
    void sendsPicturesAfterTheText() throws Exception {
        Gemini gemini = gemini(200, events(text(0, "{}"), COMPLETED), false, Duration.ofSeconds(5), Duration.ofSeconds(5));
        design(gemini, log).get(5, TimeUnit.SECONDS);
        assertEquals("\"a hut\"", JsonParser.parseString(requestBody).getAsJsonObject().get("input").toString());

        byte[] one = {(byte) 0x89, 'P', 'N', 'G', 0};
        byte[] two = {-1, -2};
        DesignRequest revised = new DesignRequest("model", "a hut", 10, 200, Map.of(),
                new DesignRequest.Revision("{}", "", List.of(one, two)), List.of());
        DesignRequest styled = new DesignRequest("model", "a hut", 10, 200, Map.of(), null,
                List.of(new DesignRequest.Reference("a", List.of(one)), new DesignRequest.Reference("b", List.of(two))));

        for (DesignRequest request : List.of(revised, styled)) {
            gemini.design(request, log::add);

            JsonArray input = JsonParser.parseString(requestBody).getAsJsonObject().getAsJsonArray("input");
            assertEquals(3, input.size());
            JsonObject text = input.get(0).getAsJsonObject();
            assertEquals(Set.of("type", "text"), text.keySet());
            assertEquals("text", text.get("type").getAsString());
            assertEquals(Prompt.input(request), text.get("text").getAsString());
            for (int i = 0; i < 2; i++) {
                JsonObject image = input.get(i + 1).getAsJsonObject();
                assertEquals(Set.of("type", "data", "mime_type"), image.keySet());
                assertEquals("image", image.get("type").getAsString());
                assertEquals("image/png", image.get("mime_type").getAsString());
                assertArrayEquals(i == 0 ? one : two, Base64.getDecoder().decode(image.get("data").getAsString()));
            }
        }
    }

    @Test
    void sendsADescribeRequest() throws Exception {
        Gemini gemini = gemini(200, events(text(0, "{}"), COMPLETED), false, Duration.ofSeconds(5), Duration.ofSeconds(5));
        SavedObject object = new SavedObject(1, 1, 1, List.of(new SavedObject.Cell(0, 0, 0, "stone")));
        DescribeRequest request = new DescribeRequest("model", List.of(
                new DescribeRequest.Item("a", object, List.of(new byte[] {1}, new byte[] {2})),
                new DescribeRequest.Item("b", object, List.of(new byte[] {3}))));

        gemini.design(request, log::add);

        JsonObject sent = JsonParser.parseString(requestBody).getAsJsonObject();
        assertEquals(request.instructions(), sent.get("system_instruction").getAsString());
        JsonArray input = sent.getAsJsonArray("input");
        assertEquals(request.input(), input.get(0).getAsJsonObject().get("text").getAsString());
        assertEquals(4, input.size());
        for (int i = 1; i <= 3; i++) {
            assertArrayEquals(new byte[] {(byte) i},
                    Base64.getDecoder().decode(input.get(i).getAsJsonObject().get("data").getAsString()));
        }
        JsonObject schema = sent.getAsJsonObject("response_format").getAsJsonObject("schema");
        assertTrue(schema.getAsJsonObject("properties").has("descriptions"));
        assertTrue(!requestBody.contains("additionalProperties"));
    }

    @Test
    void explainsHttpErrors() throws IOException {
        assertTrue(error(400, "[{\"error\":{\"message\":\"no\",\"details\":[{\"reason\":\"API_KEY_INVALID\"}]}}]").contains("keys.yml"));
        assertTrue(error(400, "[{\"error\":{\"message\":\"bad model\"}}]").contains("bad model"));
        assertTrue(error(404, "{\"error\":{\"message\":\"gone\"}}").contains("gone"));
        assertTrue(error(429, "").contains("limit"));
        assertTrue(error(502, "<html>").contains("overloaded"));
        assertTrue(retry(thrown(503, "")));
        assertTrue(!retry(thrown(429, "")));
    }

    @Test
    void asksForAMissingKey() {
        Gemini gemini = new Gemini(new ModelStream(Duration.ofSeconds(5), Duration.ofSeconds(5)), () -> "");
        BuildException e = assertThrows(BuildException.class, () -> gemini.design(REQUEST, log::add));
        assertTrue(e.getMessage().contains("keys.yml"));
    }

    @Test
    void anUnreachableServerCanBeRetried() {
        Gemini gemini = new Gemini(new ModelStream(Duration.ofSeconds(5), Duration.ofSeconds(5)), () -> "secret-key",
                URI.create("http://127.0.0.1:1/"));
        BuildException e = assertThrows(BuildException.class, () -> gemini.design(REQUEST, log::add));
        assertTrue(e.getMessage().startsWith("Couldn't reach Gemini: "), e.getMessage());
        assertTrue(retry(e));
    }

    @Test
    void explainsStreamProblems() throws IOException {
        String event = "{\"event_type\":\"error\",\"error\":{\"message\":\"boom\",\"code\":\"%s\"}}";
        assertTrue(error(200, events(event.formatted("gateway_timeout"))).contains("overloaded"));
        assertTrue(error(200, events(event.formatted("quota_exceeded"))).contains("limit"));
        assertTrue(error(200, events(event.formatted("other"))).contains("boom"));
        assertTrue(error(200, events("<html>")).contains("unexpected"));
        assertTrue(error(200, events(completed("incomplete"))).contains("too long"));
        assertTrue(error(200, events(completed("failed"))).contains("failed"));
        assertTrue(error(200, events(COMPLETED)).contains("didn't produce"));
        assertTrue(error(200, events(text(0, "{"))).contains("closed before"));
        assertTrue(retry(thrown(200, events(text(0, "{")))));
    }

    @Test
    void explainsBlockedRequests() throws IOException {
        String event = "{\"event_type\":\"error\",\"error\":{\"message\":\"Input blocked: x\",\"code\":\"%s\"}}";
        assertTrue(error(200, events(event.formatted("safety"))).contains("safety filter"));
        assertTrue(error(200, events(event.formatted("prohibited_content"))).contains("never allows"));
        assertTrue(error(400, "{\"error\":{\"code\":\"blocklist\",\"message\":\"Input blocked: x\"}}").contains("blocked list"));
    }

    @Test
    void stopsReadingADesignThatIsTooBig() throws IOException {
        // The reply never ends, so this only finishes if the design is dropped early. The number comes in two pieces.
        Gemini gemini = gemini(200, events(text(0, "{\\\"size_x\\\": 2"), text(0, "00, ")), true, Duration.ofSeconds(30), Duration.ofSeconds(30));
        assertEquals(200, assertInstanceOf(TooBigException.class, exception(design(gemini, log))).size);
    }

    @Test
    void cancellingEndsTheRequestWithoutRetrying() throws Exception {
        List<String> retries = new CopyOnWriteArrayList<>();
        CountDownLatch ended = new CountDownLatch(1);
        Gemini gemini = gemini(200, events(text(0, "{")), true, Duration.ofSeconds(30), Duration.ofSeconds(30));
        Designer retrying = new Designer(Duration.ofMillis(1));
        open.add(retrying::close);
        CompletableFuture<String> design = retrying.design((request, log) -> {
            try {
                return gemini.design(request, log);
            } finally {
                ended.countDown();
            }
        }, REQUEST, log::add, retries::add);
        assertTrue(stalled.await(5, TimeUnit.SECONDS));
        design.cancel(true);
        assertTrue(ended.await(3, TimeUnit.SECONDS));
        Thread.sleep(200);
        assertEquals(List.of(), retries);
    }

    @Test
    void givesUpWhenTheStreamGoesQuiet() throws IOException {
        Gemini gemini = gemini(200, events(text(0, "{")), true, Duration.ofMillis(300), Duration.ofSeconds(30));
        BuildException e = exception(design(gemini, log));
        assertTrue(e.getMessage().contains("nothing arrived"));
        assertTrue(!retry(e));
    }

    @Test
    void givesUpAtTheTotalLimit() throws IOException {
        Gemini gemini = gemini(200, events(text(0, "{")), true, Duration.ofSeconds(30), Duration.ofMillis(500));
        assertTrue(failure(design(gemini, log)).contains("took longer"));
    }

    @Test
    void closeEndsARunningDesign() throws Exception {
        Gemini gemini = gemini(200, events(text(0, "{")), true, Duration.ofSeconds(30), Duration.ofSeconds(30));
        CompletableFuture<String> design = design(gemini, log);
        assertTrue(stalled.await(5, TimeUnit.SECONDS));
        streams.get(gemini).close();
        failure(design);
    }
}
