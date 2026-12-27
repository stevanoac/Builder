package dev.stevanoac.builder;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** What every provider is asked: the instructions and the shape of the answer. */
final class Prompt {

    private static final String INSTRUCTIONS = """
            You design Minecraft Java Edition 26.3 builds. Answer with a short name, the size, and a list of parts.

            Coordinates: x and z are horizontal, y is up. East is +x, south is +z. Everything must be between 0 and %1$d.
            y=0 is the lowest layer and sits on top of the ground, so put the floor there.
            size_x and size_z are the width and length of the whole build, which then spans 0 to size_x-1 and 0 to size_z-1.

            Each part is one shape that fills the space between two corners (inclusive):
            - box: the whole space. A single block is a box whose corners are equal.
            - sphere: a ball or oval that touches all sides of the space.
            - dome: half a sphere, bulging toward "direction", with its flat side opposite.
            - cylinder: a round column or disc running along "direction".
            - cone, pyramid: round or square base, narrowing to a tip toward "direction".
            - ramp: a slope that rises toward "direction" (north, south, east or west).
            - line: one block thick, straight from corner 1 to corner 2, also diagonally. Join several for curves.
            Odd widths give round shapes a clean centre. Shapes that ignore "direction" still need a value: use "up".

            "hollow": true keeps only the outer shell, including flat ends and floors. A hollow ramp is just the sloped surface.
            "blocks" lists the blocks to mix at random. Repeat one to make it more common, or list one for a plain surface.
            "mirror" also places a copy across the middle of the build: "x" copies between west and east, "z" between north
            and south, "both" to all four corners. Block directions are flipped for you, so design one side only.

            Rules:
            - Parts are placed in order and later parts overwrite earlier ones. Carve doors, windows and rooms with "air".
            - Use at most %2$d blocks in total. Mirrored copies count.
            - Use real block IDs such as "stone_bricks" or "oak_log". Add states when direction matters,
              such as "oak_stairs[facing=north,half=bottom]" or "oak_log[axis=x]".
            - Stairs climb toward their "facing". For a stair roof, use a hollow ramp as high as it is deep, with stairs
              facing the same way as the ramp, then mirror it for the other side.
            - Doors and other two-block-tall blocks need both halves, such as "oak_door[half=lower]" and "oak_door[half=upper]".
            - Sand, gravel and concrete powder fall, so always put a solid block under them.
            - Nothing should float or have gaps unless that was asked for. Every room needs a way in.
            - Never use lava, fire, TNT, portals, spawners or command blocks.

            Make it look designed:
            - Pick the shape that fits: round towers, domes, sloped roofs and leaning lines, not only boxes.
            - Choose a small palette. Mix similar blocks on large surfaces, and keep frames and edges plain.
            - Give walls depth with pillars, ledges and recessed windows.
            - For statues, vehicles and animals, get the outline and proportions right first, then add details.
            - For nature, overlap several uneven shapes and avoid symmetry.
            - For pixel art and text, stand it upright, one block thick, and read it from the south side.
            """;

    // No numeric limits here: Blueprint.parse checks them, and schema constraints may slow generation.
    private static final String SCHEMA = """
            {"type": "object",
             "properties": {
               "name": {"type": "string", "description": "Short name of the build"},
               "size_x": {"type": "integer"},
               "size_z": {"type": "integer"},
               "parts": {"type": "array", "items": {
                 "type": "object",
                 "properties": {
                   "shape": {"type": "string",
                             "enum": ["box", "sphere", "dome", "cylinder", "cone", "pyramid", "ramp", "line"]},
                   "x1": {"type": "integer"},
                   "y1": {"type": "integer"},
                   "z1": {"type": "integer"},
                   "x2": {"type": "integer"},
                   "y2": {"type": "integer"},
                   "z2": {"type": "integer"},
                   "direction": {"type": "string", "enum": ["up", "down", "north", "south", "east", "west"]},
                   "hollow": {"type": "boolean"},
                   "mirror": {"type": "string", "enum": ["none", "x", "z", "both"]},
                   "blocks": {"type": "array", "items": {"type": "string"},
                              "description": "Block IDs with optional states"}
                 },
                 "required": ["shape", "x1", "y1", "z1", "x2", "y2", "z2", "direction", "hollow", "mirror", "blocks"],
                 "additionalProperties": false}}
             },
             "required": ["name", "size_x", "size_z", "parts"],
             "additionalProperties": false}
            """;

    static String instructions(DesignRequest r) {
        return INSTRUCTIONS.formatted(r.maxSize() - 1, r.maxBlocks());
    }

    /** A fresh copy, so a provider may change it. */
    static JsonObject schema() {
        return JsonParser.parseString(SCHEMA).getAsJsonObject();
    }
}
