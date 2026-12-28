package dev.stevanoac.builder.design;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.TooBigException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.IntSummaryStatistics;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;

/** A checked design: one voxel per position, in placing order. */
public record Blueprint(String name, List<Voxel> voxels, int parts) {

    private static final long MAX_SCANNED = 50_000_000;
    private static final String INCOMPLETE = "The AI's answer wasn't a complete design. Try again.";

    /**
     * Turn first, then flip. turns = clockwise quarter turns seen from above, 0-3. {@code instead} is what the AI asked
     * for if that couldn't be used, or null.
     */
    public record Voxel(int x, int y, int z, String block, boolean flipX, boolean flipZ, int turns, String instead) {

        public Voxel(int x, int y, int z, String block, boolean flipX, boolean flipZ, int turns) {
            this(x, y, z, block, flipX, flipZ, turns, null);
        }
    }

    /** A block the AI asked for that couldn't be used, what is there now, and in how many places. Names without states. */
    public record Replacement(String wanted, String used, int count) {}

    /** The corners of the space the blocks fill. */
    public record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

        public int sizeX() {
            return maxX - minX + 1;
        }

        public int sizeY() {
            return maxY - minY + 1;
        }

        public int sizeZ() {
            return maxZ - minZ + 1;
        }

        public String size() {
            return sizeX() + " x " + sizeY() + " x " + sizeZ();
        }
    }

    public Bounds bounds() {
        IntSummaryStatistics x = new IntSummaryStatistics(), y = new IntSummaryStatistics(), z = new IntSummaryStatistics();
        for (Voxel voxel : voxels) {
            x.accept(voxel.x);
            y.accept(voxel.y);
            z.accept(voxel.z);
        }
        return new Bounds(x.getMin(), y.getMin(), z.getMin(), x.getMax(), y.getMax(), z.getMax());
    }

    private record Spec(Part part, Assembly.Copies copies, List<String> blocks, long seed) {}

    public static Blueprint parse(String json, int maxSize, long maxBlocks, Map<String, SavedObject> objects,
                           BlockNames names) throws BuildException {
        String name, problem;
        int sizeX, sizeY, sizeZ;
        List<Spec> specs = new ArrayList<>();
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            name = text(root.get("name"));
            problem = root.has("problem") ? text(root.get("problem")) : "";
            sizeX = whole(root, "size_x");
            // Only used for the limit, because the parts decide the real height.
            sizeY = root.has("size_y") ? whole(root, "size_y") : 0;
            sizeZ = whole(root, "size_z");
            for (JsonElement element : root.getAsJsonArray("parts")) {
                specs.add(spec(element.getAsJsonObject()));
            }
        } catch (RuntimeException e) {
            throw new BuildException(INCOMPLETE);
        }
        if (specs.isEmpty()) {
            if (!problem.isBlank()) {
                throw new BuildException("The AI didn't design this. It said: " + problem.strip());
            }
            throw new BuildException("The AI's design was empty. Try describing it differently.");
        }
        if (sizeX < 1 || sizeZ < 1) {
            throw new BuildException(INCOMPLETE);
        }
        if (max(sizeX, sizeY, sizeZ) > maxSize) {
            throw new TooBigException(max(sizeX, sizeY, sizeZ), maxSize);
        }

        Map<String, BlockNames.Match> palette = new HashMap<>();
        Assembly assembly = new Assembly(sizeX, sizeZ);
        long written = 0, scanned = 0;
        for (Spec spec : specs) {
            Part part = spec.part;
            // Seeded per part, so a corrected design keeps its unchanged trees and block mixes.
            Random random = new Random(spec.seed);
            if (outside(part.x1(), part.x2(), maxSize) || outside(part.y1(), part.y2(), maxSize)
                    || outside(part.z1(), part.z2(), maxSize)) {
                throw new TooBigException(1 + max(part.x1(), part.y1(), part.z1(), part.x2(), part.y2(), part.z2()), maxSize);
            }
            if (spec.copies == Assembly.Copies.TURN_4 && sizeX != sizeZ) {
                throw new BuildException("The AI tried to turn something around a build that isn't square. Try again.");
            }
            checkCopied(spec, part.x1(), part.x2(), part.z1(), part.z2(), sizeX, sizeZ);

            SavedObject object = null;
            if (part.shape() == Part.Shape.OBJECT) {
                object = find(spec.blocks, objects);
            }
            scanned += object == null ? part.scanned() : object.cells().size();
            if (scanned > MAX_SCANNED) {
                throw new BuildException("The AI's design was too complicated. Ask for something simpler.");
            }

            Cells cells = new Cells((maxBlocks - written) / spec.copies.count(), maxBlocks);
            if (object != null) {
                int turns = turns(part.direction());
                int width = turns % 2 == 0 ? object.sizeX() : object.sizeZ();
                int depth = turns % 2 == 0 ? object.sizeZ() : object.sizeX();
                int x = Math.min(part.x1(), part.x2()), y = Math.min(part.y1(), part.y2()), z = Math.min(part.z1(), part.z2());
                if (x + width > maxSize || y + object.sizeY() > maxSize || z + depth > maxSize) {
                    throw new TooBigException(max(x + width, y + object.sizeY(), z + depth), maxSize);
                }
                checkCopied(spec, x, x + width - 1, z, z + depth - 1, sizeX, sizeZ);
                place(object, turns, x, y, z, names, palette, cells);
            } else if (part.shape().compareTo(Part.Shape.LINE) > 0) {
                Nature.grow(part, spec.blocks, random,
                        (x, y, z, block) -> cells.add(x, y, z, palette.computeIfAbsent(block, names::find), 0));
            } else {
                List<BlockNames.Match> blocks = spec.blocks.stream().map(block -> palette.computeIfAbsent(block, names::find)).toList();
                part.forEachCell((x, y, z) -> cells.add(x, y, z, blocks.get(random.nextInt(blocks.size())), 0));
            }
            written += (long) cells.list.size() * spec.copies.count();
            assembly.add(part, cells.list, spec.copies);
        }
        return new Blueprint(name, assembly.voxels(), specs.size());
    }

    /** The blocks that couldn't be used, most common first. */
    public List<Replacement> replacements() {
        Map<String, Replacement> found = new LinkedHashMap<>();
        for (Voxel voxel : voxels) {
            if (voxel.instead != null) {
                found.merge(BlockNames.id(voxel.instead), new Replacement(BlockNames.id(voxel.instead), BlockNames.id(voxel.block), 1),
                        (a, b) -> new Replacement(a.wanted, a.used, a.count + 1));
            }
        }
        return found.values().stream().sorted(Comparator.comparingInt(Replacement::count).reversed()).toList();
    }

    /** Uses {@code block} wherever the AI asked for {@code wanted}. */
    public Blueprint replace(String wanted, String block, BlockNames names) {
        Map<String, String> fitted = new HashMap<>();
        return new Blueprint(name, voxels.stream().map(v -> v.instead == null || !BlockNames.id(v.instead).equals(wanted) ? v
                : new Voxel(v.x, v.y, v.z, fitted.computeIfAbsent(v.instead, from -> names.fit(block, from)),
                        v.flipX, v.flipZ, v.turns, v.instead)).toList(), parts);
    }

    /** One part's cells before copying, stopped as soon as they pass the block limit. */
    private static final class Cells {
        private final List<Voxel> list = new ArrayList<>();
        private final long room, maxBlocks;

        Cells(long room, long maxBlocks) {
            this.room = room;
            this.maxBlocks = maxBlocks;
        }

        void add(int x, int y, int z, BlockNames.Match block, int turns) throws BuildException {
            if (list.size() >= room) {
                throw new BuildException("The AI's design used more than " + maxBlocks + " blocks. Ask for something smaller.");
            }
            list.add(new Voxel(x, y, z, block.block(), false, false, turns, block.instead()));
        }
    }

    private static SavedObject find(List<String> blocks, Map<String, SavedObject> objects) throws BuildException {
        if (blocks.size() != 1) {
            throw new BuildException(INCOMPLETE);
        }
        SavedObject object = objects.get(blocks.getFirst());
        if (object == null) {
            throw new BuildException("The AI used an object that doesn't exist: " + blocks.getFirst() + ". Try again.");
        }
        return object;
    }

    /** Clockwise quarter turns from the saved front, which faces south. */
    private static int turns(Part.Direction direction) {
        return switch (direction) {
            case WEST -> 1;
            case NORTH -> 2;
            case EAST -> 3;
            case UP, DOWN, SOUTH -> 0;
        };
    }

    private static void place(SavedObject object, int turns, int x, int y, int z, BlockNames names,
                              Map<String, BlockNames.Match> palette, Cells cells) throws BuildException {
        for (SavedObject.Cell cell : object.cells()) {
            BlockNames.Match block = palette.computeIfAbsent(cell.block(), names::find);
            if (block.instead() != null) {
                // The user's own file, so nothing is made up for it.
                continue;
            }
            int dx = cell.x(), dz = cell.z(), width = object.sizeX(), depth = object.sizeZ();
            for (int i = 0; i < turns; i++) {
                int turned = depth - 1 - dz;
                dz = dx;
                dx = turned;
                int swap = width;
                width = depth;
                depth = swap;
            }
            cells.add(x + dx, y + cell.y(), z + dz, block, turns);
        }
    }

    // A copy of something past the build's own size would land below zero.
    private static void checkCopied(Spec spec, int x1, int x2, int z1, int z2, int sizeX, int sizeZ) throws BuildException {
        if (spec.copies.movesAlongX() && outside(x1, x2, sizeX) || spec.copies.movesAlongZ() && outside(z1, z2, sizeZ)) {
            throw new BuildException("The AI copied something outside the size it chose for the build. Try again.");
        }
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
        // Everything but the blocks, so changing those keeps the shapes and mixes.
        JsonObject layout = part.deepCopy();
        layout.remove("blocks");
        return new Spec(
                new Part(shape, direction, hollow.getAsBoolean(),
                        whole(part, "x1"), whole(part, "y1"), whole(part, "z1"),
                        whole(part, "x2"), whole(part, "y2"), whole(part, "z2")),
                Assembly.Copies.valueOf(word(part, "copies")), blocks, layout.toString().hashCode() * 0x9E3779B97F4A7C15L);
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

    private static int max(int... values) {
        return IntStream.of(values).max().orElseThrow();
    }
}
