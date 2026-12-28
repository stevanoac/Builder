package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.design.Blueprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HistoryTest {

    private static final UUID PLAYER = new UUID(1, 2);
    private static final UUID OTHER = new UUID(3, 4);

    @TempDir
    Path folder;

    private final List<String> problems = new ArrayList<>();

    private History open() {
        return new History(folder.toFile(), problems::add);
    }

    private static Placed build(int id, int size) {
        String[] blocks = {"minecraft:stone", "minecraft:oak_stairs[facing=east,half=bottom]", "minecraft:air"};
        List<Blueprint.Voxel> voxels = new ArrayList<>();
        List<String> before = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            voxels.add(new Blueprint.Voxel(i % 50, i / 2500, i / 50 % 50, blocks[i % 3], i % 2 == 0, false, i % 4));
            before.add(i % 7 == 0 ? "minecraft:chest[facing=north]{Items:[{id:\"a\",n:'é 漢 🏠'}]}" : blocks[2]);
        }
        return new Placed(new UUID(5, 6), true, new Placed.Idea("a \"hut\" {é}", null),
                new Placed.Design("{\"name\":\"hut\"}", new Blueprint("hut", voxels, 1), "gpt-6.2"), id, -60, 3, before, 1_766_000_000_000L);
    }

    private Path file(UUID player, String name) {
        return folder.resolve(player.toString()).resolve(name);
    }

    private List<String> files(UUID player) throws IOException {
        try (Stream<Path> found = Files.list(folder.resolve(player.toString()))) {
            return found.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private void push(int from, int to) {
        try (History history = open()) {
            for (int i = from; i <= to; i++) {
                history.push(PLAYER, build(i, 3));
            }
        }
    }

    /** The x of each build, popping them all. */
    private static List<Integer> drain(History history) {
        List<Integer> all = new ArrayList<>();
        for (Placed build; (build = history.last(PLAYER)) != null; history.pop(PLAYER)) {
            all.add(build.x());
        }
        return all;
    }

    @Test
    void survivesARestartInOrder() {
        Placed first = build(1, 10), second = build(2, 10);
        try (History history = open()) {
            assertNull(history.last(PLAYER));
            history.push(PLAYER, first);
            history.push(PLAYER, second);
            assertSame(second, history.last(PLAYER));
        }
        try (History history = open()) {
            Placed read = history.last(PLAYER);
            assertEquals(second, read);
            assertSame(read, history.last(PLAYER));
            assertNull(read.idea().reference());
            assertSame(read.before().get(1), read.before().get(2));
            history.pop(PLAYER);
            assertEquals(first, history.last(PLAYER));
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void keepsTenAndSortsNumbersAsNumbers() throws IOException {
        push(1, 11);
        assertEquals(10, files(PLAYER).size());
        assertFalse(Files.exists(file(PLAYER, "1.json.gz")));
        push(12, 12);
        assertFalse(Files.exists(file(PLAYER, "2.json.gz")));
        assertTrue(Files.exists(file(PLAYER, "12.json.gz")));
        try (History history = open()) {
            assertEquals(List.of(12, 11, 10, 9, 8, 7, 6, 5, 4, 3), drain(history));
        }
        assertEquals(List.of(), files(PLAYER));
    }

    @Test
    void popRightAfterPushLeavesNoFile() throws IOException {
        try (History history = open()) {
            history.push(PLAYER, build(1, 20_000));
            history.pop(PLAYER);
            history.pop(PLAYER);
            assertNull(history.last(PLAYER));
        }
        assertEquals(List.of(), files(PLAYER));
    }

    @Test
    void brokenFileIsSetAsideAndTheNewerOneNoLongerImproves() throws IOException {
        push(1, 4);
        Files.writeString(file(PLAYER, "2.json.gz"), "not gzip");
        try (History history = open()) {
            assertTrue(history.last(PLAYER).improves());
        }
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.getFirst().contains("2.json.gz"));
        assertEquals(List.of("1.json.gz", "2.json.gz.broken", "3.json.gz", "4.json.gz"), files(PLAYER));
        assertEquals("not gzip", Files.readString(file(PLAYER, "2.json.gz.broken")));
        // Still false after another restart.
        try (History history = open()) {
            history.pop(PLAYER);
            assertEquals(3, history.last(PLAYER).x());
            assertFalse(history.last(PLAYER).improves());
            history.pop(PLAYER);
            assertTrue(history.last(PLAYER).improves());
        }
        assertEquals(1, problems.size(), problems.toString());
    }

    @Test
    void incompleteBuildsAreUnusable() throws IOException {
        push(1, 5);
        String json = json(file(PLAYER, "5.json.gz"));
        gzip(file(PLAYER, "2.json.gz"), json.replace("\"before\":[", "\"before\":[\"extra\","));
        gzip(file(PLAYER, "3.json.gz"), json.replace("\"idea\"", "\"other\""));
        gzip(file(PLAYER, "4.json.gz"), "");
        byte[] whole = Files.readAllBytes(file(PLAYER, "5.json.gz"));
        Files.write(file(PLAYER, "5.json.gz"), java.util.Arrays.copyOf(whole, whole.length - 4));
        try (History history = open()) {
            assertEquals(List.of(1), drain(history));
        }
        assertEquals(4, problems.size(), problems.toString());
        // The broken numbers are not used again.
        push(6, 6);
        assertTrue(Files.exists(file(PLAYER, "6.json.gz")));
        assertArrayEquals(java.util.Arrays.copyOf(whole, whole.length - 4),
                Files.readAllBytes(file(PLAYER, "5.json.gz.broken")));
    }

    @Test
    void cleansUpTemporaryFilesAndIgnoresForeignFolders() throws IOException {
        push(1, 1);
        Files.writeString(file(PLAYER, "2.json.gz.tmp"), "half");
        Path foreign = Files.createDirectory(folder.resolve("1-1-1-1-1"));
        Files.writeString(foreign.resolve("1.json.gz"), "mine");
        Files.writeString(folder.resolve("notes.txt"), "mine");
        try (History history = open()) {
            assertEquals(1, history.last(PLAYER).x());
            assertNull(history.last(OTHER));
            history.push(OTHER, build(9, 3));
            assertEquals(1, history.last(PLAYER).x());
            assertEquals(9, history.last(OTHER).x());
        }
        assertEquals(List.of("1.json.gz"), files(PLAYER));
        assertEquals("mine", Files.readString(foreign.resolve("1.json.gz")));
        assertEquals(List.of(), problems);
    }

    @Test
    void failedWritesAreReportedAndNothingThrowsAfterClose() throws IOException {
        Files.writeString(folder.resolve(PLAYER.toString()), "in the way");
        History history = open();
        history.push(PLAYER, build(1, 3));
        assertEquals(1, history.last(PLAYER).x());
        history.close();
        assertEquals(1, problems.size(), problems.toString());
        assertDoesNotThrow(() -> history.push(PLAYER, build(2, 3)));
        assertDoesNotThrow(() -> history.pop(PLAYER));
        assertDoesNotThrow(history::close);
        assertEquals(1, history.last(PLAYER).x());
    }

    /** A row of blocks along x. Every block replaced {@code before}. */
    private static Placed row(int from, int to, boolean improves, String before) {
        List<Blueprint.Voxel> voxels = new ArrayList<>();
        for (int x = from; x <= to; x++) {
            voxels.add(new Blueprint.Voxel(x - from, 0, 0, "minecraft:stone", false, false, 0));
        }
        return new Placed(new UUID(5, 6), improves, new Placed.Idea("row", null),
                new Placed.Design("{}", new Blueprint("row", voxels, 1), null), from, 0, 0,
                new ArrayList<>(java.util.Collections.nCopies(voxels.size(), before)), 0);
    }

    @Test
    void keepsAWaitingDesignAcrossRestarts() {
        Placed design = row(0, 1, false, "minecraft:air").withBefore(List.of());
        try (History history = open()) {
            history.setWaiting(PLAYER, design);
        }
        try (History history = open()) {
            assertEquals(design, history.waiting(PLAYER));
            assertEquals(List.of(), history.all(PLAYER));
            history.setWaiting(PLAYER, null);
        }
        try (History history = open()) {
            assertEquals(null, history.waiting(PLAYER));
        }
    }

    @Test
    void readsBuildsFromBeforeModelAndDateWereKept() throws IOException {
        Placed build = row(0, 1, true, "minecraft:air");
        com.google.gson.JsonObject old = new com.google.gson.Gson().toJsonTree(build).getAsJsonObject();
        old.remove("placed");
        old.getAsJsonObject("design").remove("model");
        Path file = file(PLAYER, "1.json.gz");
        Files.createDirectories(file.getParent());
        try (java.io.OutputStream out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(old.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        try (History history = open()) {
            assertEquals(List.of(build), history.all(PLAYER));
            assertEquals(List.of(), history.all(new UUID(9, 9)));
        }
    }

    @Test
    void changedBlocksAreSavedAndRememberedByTheBuildOnTop() {
        List<Blueprint.Voxel> voxels = List.of(new Blueprint.Voxel(0, 0, 0, "minecraft:dirt", false, false, 0, "marble[axis=y]"),
                new Blueprint.Voxel(1, 0, 0, "minecraft:dirt", false, false, 0, "marble[axis=y]"));
        try (History history = open()) {
            history.push(PLAYER, row(0, 1, false, "grass"));
            history.push(OTHER, row(1, 2, false, "stone"));
            Placed old = history.last(PLAYER);
            history.replaceLast(PLAYER, new Placed(old.world(), false, old.idea(),
                    new Placed.Design("{}", new Blueprint("row", voxels, 1), null), 0, 0, 0, old.before(), 0), (i, seen) -> seen + i);
        }
        try (History history = open()) {
            assertEquals(voxels, history.last(PLAYER).design().blueprint().voxels());
            assertEquals(List.of("grass", "grass"), history.last(PLAYER).before());
            assertEquals(List.of("stone1", "stone"), history.last(OTHER).before());
        }
    }

    @Test
    void removingACoveredBuildHandsDownWhatWasBelowIt() {
        UUID third = new UUID(7, 8);
        try (History history = open()) {
            history.push(PLAYER, row(0, 3, false, "grass"));
            history.push(OTHER, row(2, 5, false, "first"));
            history.push(third, row(3, 3, false, "second"));
            assertEquals(java.util.BitSet.valueOf(new long[]{0b1100}), history.covered(PLAYER));
            assertEquals(List.of("first", "first", "first", "first"), history.last(OTHER).before());
            history.handDown(PLAYER);
            history.handDown(PLAYER);
            history.pop(PLAYER);
            assertTrue(history.covered(third).isEmpty());
        }
        try (History history = open()) {
            assertEquals(List.of("grass", "grass", "first", "first"), history.last(OTHER).before());
            // It covers the second build, not the first.
            assertEquals(List.of("second"), history.last(third).before());
            assertEquals(java.util.BitSet.valueOf(new long[]{0b10}), history.covered(OTHER));
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void improvedVersionsCoverNothing() {
        try (History history = open()) {
            history.push(PLAYER, row(0, 3, false, "grass"));
            history.push(OTHER, row(0, 3, false, "first"));
            history.push(OTHER, row(2, 2, true, "first"));
            assertEquals(java.util.BitSet.valueOf(new long[]{0b100}), history.covered(PLAYER));
            assertEquals(4, history.beforeLast(OTHER).before().size());
            assertNull(history.beforeLast(PLAYER));
        }
    }

    @Test
    void bigBuildIsQuickEnough() throws IOException {
        Placed big = build(1, 100_000);
        long start = System.nanoTime();
        History history = open();
        history.last(PLAYER);
        history.push(PLAYER, big);
        long pushed = System.nanoTime();
        history.close();
        long written = System.nanoTime();
        try (History again = open()) {
            assertEquals(big, again.last(PLAYER));
        }
        long read = System.nanoTime();
        System.out.printf("100,000 voxels: push %d ms, write %d ms, read %d ms, %d bytes%n",
                (pushed - start) / 1_000_000, (written - pushed) / 1_000_000, (read - written) / 1_000_000,
                Files.size(file(PLAYER, "1.json.gz")));
        assertTrue(read - start < 30_000_000_000L);
    }

    private static String json(Path file) throws IOException {
        try (var in = new GZIPInputStream(Files.newInputStream(file))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void gzip(Path file, String text) throws IOException {
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
