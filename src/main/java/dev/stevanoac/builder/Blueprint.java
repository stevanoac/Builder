package dev.stevanoac.builder;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** A checked design: one voxel per position, in placing order. */
record Blueprint(String name, List<Voxel> voxels, int parts) {

    // Blocks that run commands, spawn things, teleport, or cause damage that undo can't reverse.
    private static final Pattern FORBIDDEN = Pattern.compile(
            ".*(command_block|structure_block|jigsaw|test_block|test_instance|portal|gateway|spawner|infested|lava|tnt).*"
                    + "|fire|soul_fire|moving_piston");

    private static final long MAX_SCANNED = 50_000_000;
    private static final String INCOMPLETE = "The AI's answer wasn't a complete design. Try again.";

    record Voxel(int x, int y, int z, String block, boolean flipX, boolean flipZ) {}

    private enum Mirror { NONE, X, Z, BOTH }

    private record Spec(Part part, Mirror mirror, List<String> blocks) {}

    private record Position(int x, int y, int z) {}

    static Blueprint parse(String json, int maxSize, long maxBlocks, Predicate<String> isRealBlock) throws BuildException {
        String name;
        int sizeX, sizeZ;
        List<Spec> specs = new ArrayList<>();
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            name = text(root.get("name"));
            sizeX = whole(root, "size_x");
            sizeZ = whole(root, "size_z");
            for (JsonElement element : root.getAsJsonArray("parts")) {
                specs.add(spec(element.getAsJsonObject()));
            }
        } catch (RuntimeException e) {
            throw new BuildException(INCOMPLETE);
        }
        if (specs.isEmpty()) {
            throw new BuildException("The AI's design was empty. Try describing it differently.");
        }
        if (sizeX < 1 || sizeZ < 1) {
            throw new BuildException(INCOMPLETE);
        }
        if (sizeX > maxSize || sizeZ > maxSize) {
            throw tooBig(maxSize);
        }

        Random random = new Random(json.hashCode());
        Set<String> checked = new HashSet<>();
        LinkedHashMap<Position, Voxel> voxels = new LinkedHashMap<>();
        long written = 0, scanned = 0;
        for (Spec spec : specs) {
            Part part = spec.part;
            boolean mirrorX = spec.mirror == Mirror.X || spec.mirror == Mirror.BOTH;
            boolean mirrorZ = spec.mirror == Mirror.Z || spec.mirror == Mirror.BOTH;
            if (outside(part.x1(), part.x2(), maxSize) || outside(part.y1(), part.y2(), maxSize)
                    || outside(part.z1(), part.z2(), maxSize)) {
                throw tooBig(maxSize);
            }
            // The copy of a part past size_x would land below zero.
            if (mirrorX && outside(part.x1(), part.x2(), sizeX) || mirrorZ && outside(part.z1(), part.z2(), sizeZ)) {
                throw new BuildException("The AI mirrored something outside the size it chose for the build. Try again.");
            }
            for (String block : spec.blocks) {
                if (checked.add(block)) {
                    check(block, isRealBlock);
                }
            }
            scanned += part.scanned();
            if (scanned > MAX_SCANNED) {
                throw new BuildException("The AI's design was too complicated. Ask for something simpler.");
            }

            int copies = (mirrorX ? 2 : 1) * (mirrorZ ? 2 : 1);
            long room = (maxBlocks - written) / copies;
            List<Voxel> cells = new ArrayList<>();
            part.forEachCell((x, y, z) -> {
                if (cells.size() >= room) {
                    throw new BuildException("The AI's design used more than " + maxBlocks + " blocks. Ask for something smaller.");
                }
                cells.add(new Voxel(x, y, z, spec.blocks.get(random.nextInt(spec.blocks.size())), false, false));
            });
            written += (long) cells.size() * copies;

            // Originals go in first and are never replaced by their own mirror images.
            LinkedHashMap<Position, Voxel> placed = new LinkedHashMap<>();
            for (boolean flipZ : mirrorZ ? new boolean[]{false, true} : new boolean[]{false}) {
                for (boolean flipX : mirrorX ? new boolean[]{false, true} : new boolean[]{false}) {
                    for (Voxel cell : cells) {
                        int x = flipX ? sizeX - 1 - cell.x : cell.x;
                        int z = flipZ ? sizeZ - 1 - cell.z : cell.z;
                        placed.putIfAbsent(new Position(x, cell.y, z), new Voxel(x, cell.y, z, cell.block, flipX, flipZ));
                    }
                }
            }
            placed.forEach(voxels::putLast);
        }
        return new Blueprint(name, List.copyOf(voxels.values()), specs.size());
    }

    private static Spec spec(JsonObject part) {
        Part.Shape shape = Part.Shape.valueOf(word(part, "shape"));
        Part.Direction direction = Part.Direction.valueOf(word(part, "direction"));
        if (shape == Part.Shape.RAMP && (direction == Part.Direction.UP || direction == Part.Direction.DOWN)) {
            throw new IllegalArgumentException("A ramp has to rise toward a side.");
        }
        JsonPrimitive hollow = part.getAsJsonPrimitive("hollow");
        if (!hollow.isBoolean()) {
            throw new IllegalArgumentException("hollow");
        }
        List<String> blocks = new ArrayList<>();
        for (JsonElement block : part.getAsJsonArray("blocks")) {
            blocks.add(text(block).trim().toLowerCase(Locale.ROOT));
        }
        if (blocks.isEmpty()) {
            throw new IllegalArgumentException("blocks");
        }
        return new Spec(
                new Part(shape, direction, hollow.getAsBoolean(),
                        whole(part, "x1"), whole(part, "y1"), whole(part, "z1"),
                        whole(part, "x2"), whole(part, "y2"), whole(part, "z2")),
                Mirror.valueOf(word(part, "mirror")), blocks);
    }

    private static int whole(JsonObject object, String key) {
        JsonPrimitive value = object.getAsJsonPrimitive(key);
        if (!value.isNumber()) {
            throw new IllegalArgumentException(key);
        }
        return value.getAsBigDecimal().intValueExact();
    }

    private static String text(JsonElement element) {
        JsonPrimitive value = element.getAsJsonPrimitive();
        if (!value.isString()) {
            throw new IllegalArgumentException("not text");
        }
        return value.getAsString();
    }

    private static String word(JsonObject object, String key) {
        return text(object.get(key)).toUpperCase(Locale.ROOT);
    }

    private static boolean outside(int a, int b, int limit) {
        return Math.min(a, b) < 0 || Math.max(a, b) >= limit;
    }

    private static BuildException tooBig(int maxSize) {
        return new BuildException("The AI's design was bigger than " + maxSize + " blocks across. Ask for something smaller.");
    }

    private static void check(String block, Predicate<String> isRealBlock) throws BuildException {
        String id = block.replaceFirst("\\[.*", "").replaceFirst("^minecraft:", "");
        if (FORBIDDEN.matcher(id).matches()) {
            throw new BuildException("The AI tried to use a blocked block: " + block + ". Nothing was built.");
        }
        if (!isRealBlock.test(block)) {
            throw new BuildException("The AI used a block that doesn't exist: " + block + ". Try again.");
        }
    }
}
