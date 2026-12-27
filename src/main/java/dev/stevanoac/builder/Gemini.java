package dev.stevanoac.builder;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Asks Gemini for a design. API reference: https://aistudio.google.com/api-reference/interactions */
final class Gemini {

    private static final URI ENDPOINT = URI.create("https://generativelanguage.googleapis.com/v1beta/interactions");

    private static final String INSTRUCTIONS = """
            You design Minecraft Java Edition 26.3 builds. Answer with a short name and a list of boxes.
            Each box fills every block between two corners (inclusive) with one block type.
            A single block is a box whose corners are equal.

            Coordinates: x and z are horizontal, y is up. Everything must be between 0 and %1$d.
            y=0 is the lowest layer and sits on top of the ground, so put the floor there.

            Rules:
            - Boxes are placed in order and later boxes overwrite earlier ones. Carve doors, windows and rooms with "air".
            - "hollow": true places only the outer shell of the box: walls, floor and ceiling.
            - Use at most %2$d blocks in total.
            - Use real block IDs such as "stone_bricks" or "oak_log". Add states when direction matters,
              such as "oak_stairs[facing=north,half=bottom]" or "oak_log[axis=x]".
            - Doors and other two-block-tall blocks need both halves, such as "oak_door[half=lower]" and "oak_door[half=upper]".
            - Sand, gravel and concrete powder fall, so always put a solid block under them.
            - Never use lava, fire, TNT, portals, spawners or command blocks.

            Make it look designed: mix two or three related blocks, add depth to walls, and include small details.
            """;

    // No numeric limits here: Blueprint.parse checks them, and schema constraints may slow generation.
    private static final String BOX_SCHEMA = """
            {"type": "object",
             "properties": {
               "name": {"type": "string", "description": "Short name of the build"},
               "boxes": {"type": "array", "items": {
                 "type": "object",
                 "properties": {
                   "x1": {"type": "integer"},
                   "y1": {"type": "integer"},
                   "z1": {"type": "integer"},
                   "x2": {"type": "integer"},
                   "y2": {"type": "integer"},
                   "z2": {"type": "integer"},
                   "block": {"type": "string", "description": "Block ID with optional states"},
                   "hollow": {"type": "boolean"}
                 },
                 "required": ["x1", "y1", "z1", "x2", "y2", "z2", "block", "hollow"]}}
             },
             "required": ["name", "boxes"]}
            """;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final URI endpoint;
    private final Duration idleLimit;
    private final Duration totalLimit;

    Gemini() {
        this(ENDPOINT, Duration.ofMinutes(2), Duration.ofMinutes(10));
    }

    Gemini(URI endpoint, Duration idleLimit, Duration totalLimit) {
        this.endpoint = endpoint;
        this.idleLimit = idleLimit;
        this.totalLimit = totalLimit;
    }

    /** Completes with the design JSON, or with a BuildException. {@code log} is called from a background thread. */
    CompletableFuture<String> design(String key, String model, String description, int maxSize, long maxBlocks,
                                     Consumer<String> log) {
        CompletableFuture<String> result = new CompletableFuture<>();
        Thread.startVirtualThread(() -> {
            try {
                result.complete(request(key, body(model, description, maxSize, maxBlocks), log));
            } catch (BuildException e) {
                result.completeExceptionally(e);
            } catch (Exception e) {
                String cause = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                result.completeExceptionally(new BuildException("Couldn't reach Gemini: " + cause));
            }
        });
        return result;
    }

    private static String body(String model, String description, int maxSize, long maxBlocks) {
        JsonObject format = new JsonObject();
        format.addProperty("type", "text");
        format.addProperty("mime_type", "application/json");
        format.add("schema", JsonParser.parseString(BOX_SCHEMA));

        JsonObject config = new JsonObject();
        config.addProperty("thinking_summaries", "auto");

        JsonObject body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("system_instruction", INSTRUCTIONS.formatted(maxSize - 1, maxBlocks));
        body.addProperty("input", description);
        body.add("response_format", format);
        body.add("generation_config", config);
        body.addProperty("store", false);
        body.addProperty("stream", true);
        return body.toString();
    }

    private String request(String key, String body, Consumer<String> log)
            throws BuildException, IOException, InterruptedException {
        long start = System.nanoTime();
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(idleLimit)
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpConnectTimeoutException e) {
            throw e;
        } catch (HttpTimeoutException e) {
            throw new BuildException("Gemini didn't reply within " + idleLimit.toSeconds() + " seconds.");
        }

        try (InputStream stream = response.body();
             Watchdog watchdog = new Watchdog(stream, start)) {
            BufferedReader lines = new BufferedReader(new InputStreamReader(watchdog.stream, StandardCharsets.UTF_8));
            try {
                if (response.statusCode() != 200) {
                    String error = lines.lines().collect(Collectors.joining("\n"));
                    watchdog.check();
                    throw new BuildException(explainError(response.statusCode(), error));
                }
                log.accept("Connected to Gemini, waiting for the design.");
                return readStream(lines, watchdog, start, log);
            } catch (IOException | java.io.UncheckedIOException e) {
                watchdog.check();
                throw e;
            }
        }
    }

    private String readStream(BufferedReader lines, Watchdog watchdog, long start, Consumer<String> log)
            throws BuildException, IOException {
        StringBuilder text = new StringBuilder();
        Set<Integer> thoughts = new HashSet<>();
        long lastProgress = 0;
        for (String line; (line = lines.readLine()) != null; ) {
            watchdog.lastLine = System.nanoTime();
            if (!line.startsWith("data:")) {
                continue;
            }
            String data = line.substring(5).strip();
            if (data.isEmpty() || data.equals("[DONE]")) {
                continue;
            }
            try {
                JsonObject event = JsonParser.parseString(data).getAsJsonObject();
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
                            delta.getAsJsonObject("content").get("text").getAsString()
                                    .replace("**", "").lines().map(String::strip).filter(s -> !s.isEmpty()).findFirst()
                                    .ifPresent(summary -> log.accept("Thinking: " + summary));
                        } else if (type.equals("text") && !thoughts.contains(event.get("index").getAsInt())) {
                            long now = System.nanoTime();
                            if (text.isEmpty()) {
                                log.accept("Gemini started writing the design after " + seconds(start) + " s.");
                                lastProgress = now;
                            }
                            text.append(delta.get("text").getAsString());
                            if (now - lastProgress >= Duration.ofSeconds(10).toNanos()) {
                                log.accept("Still writing: " + text.length() + " characters so far.");
                                lastProgress = now;
                            }
                        }
                    }
                    case "error" -> {
                        JsonObject error = event.getAsJsonObject("error");
                        throw new BuildException(explainStreamError(
                                error.has("code") ? error.get("code").getAsString() : "",
                                error.get("message").getAsString()));
                    }
                    case "interaction.completed" -> {
                        return finish(event.getAsJsonObject("interaction"), text.toString(), start, log);
                    }
                    default -> {
                    }
                }
            } catch (RuntimeException e) {
                log.accept("Couldn't read this part of the reply (" + e + "): " + data.substring(0, Math.min(300, data.length())));
                throw new BuildException("Gemini sent back something unexpected. Try again.");
            }
        }
        watchdog.check();
        throw new BuildException("The connection to Gemini closed before the design was finished. Try again.");
    }

    private static String finish(JsonObject interaction, String text, long start, Consumer<String> log)
            throws BuildException {
        String status = interaction.get("status").getAsString();
        String tokens = "";
        if (interaction.has("usage")) {
            JsonObject usage = interaction.getAsJsonObject("usage");
            tokens = " Tokens: " + count(usage, "total_input_tokens") + " in, " + count(usage, "total_output_tokens")
                    + " out, " + count(usage, "total_thought_tokens") + " thinking.";
        }
        log.accept("Gemini finished in " + seconds(start) + " s." + tokens);
        if (status.equals("incomplete")) {
            throw new BuildException("The design was too long for Gemini to finish. Ask for something smaller or simpler.");
        }
        if (!status.equals("completed") || text.isEmpty()) {
            throw new BuildException("Gemini didn't produce a design (" + status + "). Try wording it differently.");
        }
        return text;
    }

    private static String count(JsonObject usage, String field) {
        return usage.has(field) ? usage.get(field).getAsString() : "?";
    }

    private static long seconds(long start) {
        return Duration.ofNanos(System.nanoTime() - start).toSeconds();
    }

    private static String explainStreamError(String code, String message) {
        return switch (code) {
            case "rate_limit_exceeded", "quota_exceeded", "too_many_requests" -> explainError(429, "");
            case "service_unavailable", "api_error", "deadline_exceeded", "gateway_timeout" -> overloaded(code);
            default -> "Gemini reported an error: " + message;
        };
    }

    private static String overloaded(String code) {
        return "Gemini is overloaded or down right now (" + code + "). Try again in a minute, or switch with /builder model.";
    }

    private static String explainError(int httpStatus, String body) {
        if (httpStatus == 401 || body.contains("API_KEY_INVALID")) {
            return "Gemini rejected your API key. Check keys.yml.";
        }
        if (httpStatus == 429) {
            return "You've hit Gemini's free limit. Wait a minute and try again. If it keeps happening, the daily limit is used up.";
        }
        if (httpStatus >= 500) {
            return overloaded("HTTP " + httpStatus);
        }
        String message = "no details given";
        try {
            var root = JsonParser.parseString(body);
            // Real errors arrive wrapped in an array, although the docs show a plain object.
            JsonObject error = (root.isJsonArray() ? root.getAsJsonArray().get(0) : root).getAsJsonObject();
            message = error.getAsJsonObject("error").get("message").getAsString();
        } catch (RuntimeException ignored) {
            // Not JSON; the status code is all we have.
        }
        return "Gemini refused the request (" + httpStatus + "): " + message;
    }

    void close() {
        http.shutdownNow();
    }

    /** Closes a response body that goes quiet or runs too long, which unblocks the reader. */
    private final class Watchdog implements AutoCloseable {

        final InputStream stream;
        volatile long lastLine = System.nanoTime();
        private volatile String reason;
        private final Thread thread;

        Watchdog(InputStream stream, long start) {
            this.stream = stream;
            thread = Thread.startVirtualThread(() -> {
                try {
                    while (true) {
                        long now = System.nanoTime();
                        long idleLeft = idleLimit.toNanos() - (now - lastLine);
                        long totalLeft = totalLimit.toNanos() - (now - start);
                        if (idleLeft <= 0 || totalLeft <= 0) {
                            reason = totalLeft <= 0
                                    ? "Gemini took longer than " + totalLimit.toMinutes() + " minutes, so I stopped waiting."
                                    : "Gemini stopped responding: nothing arrived for " + idleLimit.toSeconds() + " seconds.";
                            stream.close();
                            return;
                        }
                        Thread.sleep(Duration.ofNanos(Math.min(idleLeft, totalLeft)));
                    }
                } catch (InterruptedException | IOException ignored) {
                    // Interrupted: the request is over. A failed close leaves nothing more to try.
                }
            });
        }

        void check() throws BuildException {
            if (reason != null) {
                throw new BuildException(reason);
            }
        }

        @Override
        public void close() {
            thread.interrupt();
        }
    }
}
