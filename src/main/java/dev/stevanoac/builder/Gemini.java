package dev.stevanoac.builder;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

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

    private static final String BOX_SCHEMA = """
            {"type": "object",
             "properties": {
               "name": {"type": "string", "description": "Short name of the build"},
               "boxes": {"type": "array", "minItems": 1, "items": {
                 "type": "object",
                 "properties": {
                   "x1": {"type": "integer", "minimum": 0, "maximum": %1$d},
                   "y1": {"type": "integer", "minimum": 0, "maximum": %1$d},
                   "z1": {"type": "integer", "minimum": 0, "maximum": %1$d},
                   "x2": {"type": "integer", "minimum": 0, "maximum": %1$d},
                   "y2": {"type": "integer", "minimum": 0, "maximum": %1$d},
                   "z2": {"type": "integer", "minimum": 0, "maximum": %1$d},
                   "block": {"type": "string", "description": "Block ID with optional states"},
                   "hollow": {"type": "boolean"}
                 },
                 "required": ["x1", "y1", "z1", "x2", "y2", "z2", "block", "hollow"]}}
             },
             "required": ["name", "boxes"]}
            """;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    CompletableFuture<HttpResponse<String>> design(String key, String model, String description, int maxSize, long maxBlocks) {
        JsonObject format = new JsonObject();
        format.addProperty("type", "text");
        format.addProperty("mime_type", "application/json");
        format.add("schema", JsonParser.parseString(BOX_SCHEMA.formatted(maxSize - 1)));

        JsonObject body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("system_instruction", INSTRUCTIONS.formatted(maxSize - 1, maxBlocks));
        body.addProperty("input", description);
        body.add("response_format", format);
        body.addProperty("store", false);

        HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
                .timeout(Duration.ofMinutes(5))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    /** Pulls the design JSON out of a response, or explains what went wrong. */
    static String readAnswer(int httpStatus, String body) throws BuildException {
        if (httpStatus != 200) {
            throw new BuildException(explainError(httpStatus, body));
        }
        String status;
        StringBuilder text = new StringBuilder();
        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            status = root.get("status").getAsString();
            if (root.has("steps")) {
                for (JsonElement element : root.getAsJsonArray("steps")) {
                    JsonObject step = element.getAsJsonObject();
                    if (!step.get("type").getAsString().equals("model_output") || !step.has("content")) {
                        continue;
                    }
                    for (JsonElement part : step.getAsJsonArray("content")) {
                        if (part.getAsJsonObject().has("text")) {
                            text.append(part.getAsJsonObject().get("text").getAsString());
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            throw new BuildException("Gemini sent back something unexpected. Try again.");
        }
        if (status.equals("incomplete")) {
            throw new BuildException("The design was too long for Gemini to finish. Ask for something smaller or simpler.");
        }
        if (!status.equals("completed") || text.isEmpty()) {
            throw new BuildException("Gemini didn't produce a design (" + status + "). Try wording it differently.");
        }
        return text.toString();
    }

    private static String explainError(int httpStatus, String body) {
        if (httpStatus == 401 || body.contains("API_KEY_INVALID")) {
            return "Gemini rejected your API key. Check keys.yml.";
        }
        if (httpStatus == 429) {
            return "You've hit Gemini's free limit. Wait a minute and try again. If it keeps happening, the daily limit is used up.";
        }
        if (httpStatus >= 500) {
            return "Gemini is overloaded or down right now. Try again in a minute.";
        }
        String message = "no details given";
        try {
            JsonElement root = JsonParser.parseString(body);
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
}
