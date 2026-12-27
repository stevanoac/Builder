package dev.stevanoac.builder;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** A checked design. Boxes are placed in order, so later ones overwrite earlier ones. */
record Blueprint(String name, List<Box> boxes) {

    // Blocks that run commands, spawn things, teleport, or cause damage that undo can't reverse.
    private static final Pattern FORBIDDEN = Pattern.compile(
            ".*(command_block|structure_block|jigsaw|test_block|test_instance|portal|gateway|spawner|infested|lava|tnt).*"
                    + "|fire|soul_fire|moving_piston");

    record Box(int x1, int y1, int z1, int x2, int y2, int z2, String block, boolean hollow) {

        long blockCount() {
            long x = x2 - x1 + 1, y = y2 - y1 + 1, z = z2 - z1 + 1;
            long inside = hollow ? Math.max(0, x - 2) * Math.max(0, y - 2) * Math.max(0, z - 2) : 0;
            return x * y * z - inside;
        }
    }

    static Blueprint parse(String json, int maxSize, long maxBlocks, Predicate<String> isRealBlock) throws BuildException {
        String name;
        List<Box> boxes = new ArrayList<>();
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            name = root.get("name").getAsString();
            for (JsonElement element : root.getAsJsonArray("boxes")) {
                JsonObject box = element.getAsJsonObject();
                int x1 = whole(box, "x1"), y1 = whole(box, "y1"), z1 = whole(box, "z1");
                int x2 = whole(box, "x2"), y2 = whole(box, "y2"), z2 = whole(box, "z2");
                boxes.add(new Box(
                        Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                        Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2),
                        box.get("block").getAsString().trim().toLowerCase(Locale.ROOT),
                        box.has("hollow") && box.get("hollow").getAsBoolean()));
            }
        } catch (RuntimeException e) {
            throw new BuildException("The AI's answer wasn't a complete design. Try again.");
        }
        if (boxes.isEmpty()) {
            throw new BuildException("The AI's design was empty. Try describing it differently.");
        }

        long total = 0;
        for (Box box : boxes) {
            if (box.x1 < 0 || box.y1 < 0 || box.z1 < 0 || box.x2 >= maxSize || box.y2 >= maxSize || box.z2 >= maxSize) {
                throw new BuildException("The AI's design was bigger than " + maxSize + " blocks across. Ask for something smaller.");
            }
            total += box.blockCount();
            if (total > maxBlocks) {
                throw new BuildException("The AI's design used more than " + maxBlocks + " blocks. Ask for something smaller.");
            }
            if (isForbidden(box.block)) {
                throw new BuildException("The AI tried to use a blocked block: " + box.block + ". Nothing was built.");
            }
            if (!isRealBlock.test(box.block)) {
                throw new BuildException("The AI used a block that doesn't exist: " + box.block + ". Try again.");
            }
        }
        return new Blueprint(name, List.copyOf(boxes));
    }

    private static int whole(JsonObject box, String key) {
        return box.get(key).getAsBigDecimal().intValueExact();
    }

    private static boolean isForbidden(String block) {
        String id = block.replaceFirst("\\[.*", "").replaceFirst("^minecraft:", "");
        return FORBIDDEN.matcher(id).matches();
    }
}
