package dev.stevanoac.builder.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import dev.stevanoac.builder.design.Blueprint;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Each player's last builds, newest first, kept on disk so they survive a restart. */
public final class History implements AutoCloseable {

    private static final int LIMIT = 10;
    private static final String SUFFIX = ".json.gz", WAITING = "waiting" + SUFFIX;
    private static final Pattern NAME = Pattern.compile("(\\d{1,18})\\.json\\.gz(\\.broken)?");

    private static final class Saved {
        final UUID player;
        final long number;
        Placed build;

        Saved(UUID player, long number, Placed build) {
            this.player = player;
            this.number = number;
            this.build = build;
        }
    }

    private record Position(int x, int y, int z) {}

    private final Path folder;
    private final Consumer<String> problem;
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    // shortcut: every player's builds are loaded at startup. Load them when a player joins if a big server needs less memory.
    private final Map<UUID, Deque<Saved>> players = new HashMap<>();
    /** Shared by all players, so a higher number always means a newer build. Older files counted per player, so between players their order is a guess. */
    private long highest;
    private final CompletableFuture<Void> loading;
    private final Map<UUID, Placed> waiting = new HashMap<>();

    /** Starts reading the folder in the background. problem may be called from any thread. */
    public History(File folder, Consumer<String> problem) {
        this.folder = folder.toPath().toAbsolutePath();
        this.problem = problem;
        loading = CompletableFuture.runAsync(this::load, disk);
    }

    /** The player's newest build, or null. */
    public Placed last(UUID player) {
        loading.join();
        Saved saved = newest(player);
        return saved == null ? null : saved.build;
    }

    /** A finished design the player hasn't placed yet, or null. It has nothing in {@code before}. */
    public Placed waiting(UUID player) {
        loading.join();
        return waiting.get(player);
    }

    /** {@code build} is null once it is placed or discarded. */
    public void setWaiting(UUID player, Placed build) {
        loading.join();
        Path file = folder.resolve(player.toString()).resolve(WAITING);
        if (build != null) {
            waiting.put(player, build);
            queue(() -> write(file, build));
        } else if (waiting.remove(player) != null) {
            queue(() -> delete(file));
        }
    }

    /** The player's builds, newest first. */
    public List<Placed> all(UUID player) {
        loading.join();
        return players.getOrDefault(player, new ArrayDeque<>()).stream().map(saved -> saved.build).toList();
    }

    /** The build the player made before their newest one, or null. */
    public Placed beforeLast(UUID player) {
        loading.join();
        Deque<Saved> newestFirst = players.get(player);
        return newestFirst == null ? null : newestFirst.stream().skip(1).findFirst().map(saved -> saved.build).orElse(null);
    }

    private Saved newest(UUID player) {
        Deque<Saved> newestFirst = players.get(player);
        return newestFirst == null ? null : newestFirst.peekFirst();
    }

    /** Changes what a block of a build on top saw below it: the index of the block in the build below, and what it saw. */
    public interface Below {
        String now(int index, String seen);
    }

    /** Which blocks of the player's newest build are under someone else's newer build, as indexes of its voxels. */
    public BitSet covered(UUID player) {
        return cover(player, null);
    }

    /** Makes the builds on top of the player's newest one remember what was below it, so it can be removed from under them. */
    public void handDown(UUID player) {
        Placed below = last(player);
        cover(player, (index, seen) -> below.before().get(index));
    }

    /** Changes the player's newest build, and what the builds on top of it remember of it. */
    public void replaceLast(UUID player, Placed build, Below below) {
        cover(player, below);
        Saved saved = newest(player);
        saved.build = build;
        queue(() -> write(file(player, saved.number), build));
    }

    private BitSet cover(UUID player, Below change) {
        loading.join();
        BitSet covered = new BitSet();
        Saved below = newest(player);
        if (below == null) {
            return covered;
        }
        List<Saved> above = players.values().stream().flatMap(History::standing)
                .filter(saved -> saved.number > below.number && saved.build.world().equals(below.build.world()))
                .sorted(Comparator.comparingLong(saved -> saved.number)).toList();
        if (above.isEmpty()) {
            return covered;
        }
        List<Blueprint.Voxel> voxels = below.build.design().blueprint().voxels();
        Map<Position, Integer> indexes = new HashMap<>();
        for (int i = 0; i < voxels.size(); i++) {
            indexes.put(position(below.build, voxels.get(i)), i);
        }
        for (Saved saved : above) {
            List<Blueprint.Voxel> covering = saved.build.design().blueprint().voxels();
            List<String> before = new ArrayList<>(saved.build.before());
            boolean changed = false;
            for (int i = 0; i < covering.size(); i++) {
                Integer index = indexes.get(position(saved.build, covering.get(i)));
                // Only the lowest build on top saw this block. The ones above it saw that build.
                if (index != null && !covered.get(index)) {
                    covered.set(index);
                    if (change != null) {
                        String now = change.now(index, before.get(i));
                        changed |= !now.equals(before.set(i, now));
                    }
                }
            }
            if (changed) {
                Placed build = saved.build.withBefore(before);
                saved.build = build;
                queue(() -> write(file(saved.player, saved.number), build));
            }
        }
        return covered;
    }

    /** The builds that are in the world, leaving out versions that were improved. */
    private static Stream<Saved> standing(Deque<Saved> newestFirst) {
        List<Saved> standing = new ArrayList<>();
        boolean replaced = false;
        for (Saved saved : newestFirst) {
            if (!replaced) {
                standing.add(saved);
            }
            replaced = saved.build.improves();
        }
        return standing.stream();
    }

    private static Position position(Placed build, Blueprint.Voxel voxel) {
        return new Position(build.x() + voxel.x(), build.y() + voxel.y(), build.z() + voxel.z());
    }

    public void push(UUID player, Placed build) {
        loading.join();
        Deque<Saved> newestFirst = players.computeIfAbsent(player, id -> new ArrayDeque<>());
        long number = ++highest;
        newestFirst.addFirst(new Saved(player, number, build));
        queue(() -> write(file(player, number), build));
        if (newestFirst.size() > LIMIT) {
            long oldest = newestFirst.removeLast().number;
            queue(() -> delete(file(player, oldest)));
        }
    }

    /** Forgets the newest build. */
    public void pop(UUID player) {
        loading.join();
        Deque<Saved> newestFirst = players.get(player);
        Saved saved = newestFirst == null ? null : newestFirst.pollFirst();
        if (saved != null) {
            queue(() -> delete(file(player, saved.number)));
        }
    }

    /** Waits for unfinished writes. */
    @Override
    public void close() {
        disk.shutdown();
        try {
            if (!disk.awaitTermination(10, TimeUnit.SECONDS)) {
                problem.accept("Saving builds took too long. The latest ones may not be saved.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            problem.accept("Saving builds was interrupted. The latest ones may not be saved.");
        }
    }

    private void queue(Runnable task) {
        try {
            disk.execute(task);
        } catch (RejectedExecutionException e) {
            problem.accept("Couldn't save a change to the build history: it is already closed.");
        }
    }

    private Path file(UUID player, long number) {
        return folder.resolve(player.toString()).resolve(number + SUFFIX);
    }

    private void load() {
        if (Files.notExists(folder)) {
            return;
        }
        try (DirectoryStream<Path> directories = Files.newDirectoryStream(folder, Files::isDirectory)) {
            for (Path directory : directories) {
                String name = directory.getFileName().toString();
                try {
                    UUID player = UUID.fromString(name);
                    if (player.toString().equals(name)) {
                        load(player, directory);
                    }
                } catch (IllegalArgumentException e) {
                    // Not a player's folder.
                }
            }
        } catch (IOException | RuntimeException e) {
            problem.accept("Couldn't read the saved builds in " + folder + ": " + reason(e));
        }
    }

    private void load(UUID player, Path directory) {
        Deque<Saved> newestFirst = new ArrayDeque<>();
        TreeMap<Long, Path> files = new TreeMap<>();
        try (DirectoryStream<Path> found = Files.newDirectoryStream(directory)) {
            for (Path file : found) {
                String name = file.getFileName().toString();
                Matcher matcher = NAME.matcher(name);
                if (name.endsWith(".tmp")) {
                    delete(file);
                } else if (name.equals(WAITING)) {
                    try {
                        waiting.put(player, read(file, false));
                    } catch (IOException | RuntimeException e) {
                        problem.accept("The design waiting to be placed can't be used (" + file + "): " + reason(e));
                    }
                } else if (matcher.matches()) {
                    long number = Long.parseLong(matcher.group(1));
                    // Broken files count too, so their numbers aren't used again.
                    highest = Math.max(highest, number);
                    if (matcher.group(2) == null) {
                        files.put(number, file);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            problem.accept("Couldn't read the saved builds in " + directory + ": " + reason(e));
            return;
        }
        List<Path> broken = new ArrayList<>();
        files.forEach((number, file) -> {
            Placed build;
            try {
                build = read(file, true);
            } catch (IOException | RuntimeException e) {
                problem.accept("Saved build " + number + " can't be used (" + file + "): " + reason(e));
                broken.add(file);
                return;
            }
            if (!broken.isEmpty()) {
                // What it replaced is gone. Saved before the rename, so a crash in between can't lose this.
                build = build.alone();
                if (write(file, build)) {
                    setAside(broken);
                }
            }
            newestFirst.addFirst(new Saved(player, number, build));
            if (newestFirst.size() > LIMIT) {
                delete(file(player, newestFirst.removeLast().number));
            }
        });
        setAside(broken);
        players.put(player, newestFirst);
    }

    private void setAside(List<Path> broken) {
        for (Path file : broken) {
            try {
                Files.move(file, file.resolveSibling(file.getFileName() + ".broken"));
            } catch (IOException e) {
                problem.accept("Couldn't rename " + file + ": " + reason(e));
            }
        }
        broken.clear();
    }

    private static Placed read(Path file, boolean placed) throws IOException {
        Placed build;
        try (Reader reader = new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)),
                StandardCharsets.UTF_8)) {
            build = sharingStrings().fromJson(reader, Placed.class);
        }
        if (build == null || build.world() == null || build.idea() == null || build.idea().description() == null
                || build.design() == null || build.design().json() == null || build.design().blueprint() == null
                || build.design().blueprint().name() == null || build.design().blueprint().voxels() == null
                || build.before() == null || placed && build.before().size() != build.design().blueprint().voxels().size()
                || build.before().stream().anyMatch(block -> block == null)
                || build.design().blueprint().voxels().stream().anyMatch(v -> v == null || v.block() == null)) {
            throw new IOException("parts of it are missing.");
        }
        return build;
    }

    /** The same few block names repeat thousands of times, so keep one copy of each. */
    private static Gson sharingStrings() {
        Map<String, String> seen = new HashMap<>();
        return new GsonBuilder().registerTypeAdapter(String.class, new TypeAdapter<String>() {
            @Override
            public String read(JsonReader in) throws IOException {
                if (in.peek() == JsonToken.NULL) {
                    in.nextNull();
                    return null;
                }
                return seen.computeIfAbsent(in.nextString(), text -> text);
            }

            @Override
            public void write(JsonWriter out, String value) throws IOException {
                out.value(value);
            }
        }).create();
    }

    private boolean write(Path file, Placed build) {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(temporary)),
                    StandardCharsets.UTF_8)) {
                new Gson().toJson(build, writer);
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            problem.accept("Couldn't save the build " + file + ": " + reason(e));
            return false;
        }
    }

    private void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            problem.accept("Couldn't delete " + file + ": " + reason(e));
        }
    }

    private static String reason(Exception e) {
        if (e instanceof AccessDeniedException) {
            return "access was denied.";
        }
        // Gson wraps the file error it ran into.
        Throwable cause = e.getCause() != null ? e.getCause() : e;
        return cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
    }
}
