package dev.stevanoac.builder;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** What every provider is asked: the instructions and the shape of the answer. */
final class Prompt {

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
                 "required": ["x1", "y1", "z1", "x2", "y2", "z2", "block", "hollow"],
                 "additionalProperties": false}}
             },
             "required": ["name", "boxes"],
             "additionalProperties": false}
            """;

    static String instructions(DesignRequest r) {
        return INSTRUCTIONS.formatted(r.maxSize() - 1, r.maxBlocks());
    }

    /** A fresh copy, so a provider may change it. */
    static JsonObject schema() {
        return JsonParser.parseString(BOX_SCHEMA).getAsJsonObject();
    }
}
