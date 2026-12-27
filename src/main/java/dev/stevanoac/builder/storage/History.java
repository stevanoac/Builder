package dev.stevanoac.builder.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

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
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Each player's last builds, newest first, kept on disk so they survive a restart. */
public final class History implements AutoCloseable {

    private static final int LIMIT = 10;
    private static final String SUFFIX = ".json.gz";
    private static final Pattern NAME = Pattern.compile("(\\d{1,18})\\.json\\.gz(\\.broken)?");

    private record Saved(long number, Placed build) {}

    private static final class Builds {
        final Deque<Saved> newestFirst = new ArrayDeque<>();
        long highest;
    }

    private final Path folder;
    private final Consumer<String> problem;
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    // shortcut: every player's builds are loaded at startup. Load them when a player joins if a big server needs less memory.
    private final Map<UUID, Builds> players = new HashMap<>();
    private final CompletableFuture<Void> loading;

    /** Starts reading the folder in the background. problem may be called from any thread. */
    public History(File folder, Consumer<String> problem) {
        this.folder = folder.toPath().toAbsolutePath();
        this.problem = problem;
        loading = CompletableFuture.runAsync(this::load, disk);
    }

    /** The player's newest build, or null. */
    public Placed last(UUID player) {
        loading.join();
        Builds builds = players.get(player);
        Saved saved = builds == null ? null : builds.newestFirst.peekFirst();
        return saved == null ? null : saved.build();
    }

    public void push(UUID player, Placed build) {
        loading.join();
        Builds builds = players.computeIfAbsent(player, id -> new Builds());
        long number = ++builds.highest;
        builds.newestFirst.addFirst(new Saved(number, build));
        queue(() -> write(file(player, number), build));
        if (builds.newestFirst.size() > LIMIT) {
            long oldest = builds.newestFirst.removeLast().number();
            queue(() -> delete(file(player, oldest)));
        }
    }

    /** Forgets the newest build. */
    public void pop(UUID player) {
        loading.join();
        Builds builds = players.get(player);
        Saved saved = builds == null ? null : builds.newestFirst.pollFirst();
        if (saved != null) {
            queue(() -> delete(file(player, saved.number())));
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
        Builds builds = new Builds();
        TreeMap<Long, Path> files = new TreeMap<>();
        try (DirectoryStream<Path> found = Files.newDirectoryStream(directory)) {
            for (Path file : found) {
                String name = file.getFileName().toString();
                Matcher matcher = NAME.matcher(name);
                if (name.endsWith(".tmp")) {
                    delete(file);
                } else if (matcher.matches()) {
                    long number = Long.parseLong(matcher.group(1));
                    // Broken files count too, so their numbers aren't used again.
                    builds.highest = Math.max(builds.highest, number);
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
                build = read(file);
            } catch (IOException | RuntimeException e) {
                problem.accept("Saved build " + number + " can't be used (" + file + "): " + reason(e));
                broken.add(file);
                return;
            }
            if (!broken.isEmpty()) {
                // What it replaced is gone. Saved before the rename, so a crash in between can't lose this.
                build = new Placed(build.world(), false, build.idea(), build.design(),
                        build.x(), build.y(), build.z(), build.before());
                if (write(file, build)) {
                    setAside(broken);
                }
            }
            builds.newestFirst.addFirst(new Saved(number, build));
            if (builds.newestFirst.size() > LIMIT) {
                delete(file(player, builds.newestFirst.removeLast().number()));
            }
        });
        setAside(broken);
        players.put(player, builds);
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

    private static Placed read(Path file) throws IOException {
        Placed build;
        try (Reader reader = new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)),
                StandardCharsets.UTF_8)) {
            build = sharingStrings().fromJson(reader, Placed.class);
        }
        if (build == null || build.world() == null || build.idea() == null || build.idea().description() == null
                || build.design() == null || build.design().json() == null || build.design().blueprint() == null
                || build.design().blueprint().name() == null || build.design().blueprint().voxels() == null
                || build.before() == null || build.before().size() != build.design().blueprint().voxels().size()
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
