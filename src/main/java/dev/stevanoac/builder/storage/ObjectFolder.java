package dev.stevanoac.builder.storage;

import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.BuiltInClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardWriter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.block.BlockState;
import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.error.BuildException;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/** The user's own .schem and older .schematic files, which the AI may place in its designs. */
public final class ObjectFolder {

    // shortcut: every file is read again for each build. Cache by date if a large folder makes builds slow to start.
    private static final int MAX_FILES = 100;
    private static final long MAX_BYTES = 5_000_000;

    private final File folder;
    private final Descriptions descriptions;

    public ObjectFolder(File folder, Descriptions descriptions) {
        this.folder = folder;
        this.descriptions = descriptions;
    }

    /** How many files there are, without checking whether they can be used. */
    public int count() {
        return files().length;
    }

    private File[] files() {
        File[] files = folder.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).matches(".+\\.schem(atic)?"));
        return files == null ? new File[0] : files;
    }

    /** Reads every file. Slow, so never call it on the main thread. Files that can't be used are explained to {@code problem}. */
    public Map<String, SavedObject> load(int maxSize, Consumer<String> problem) {
        Map<String, SavedObject> objects = new TreeMap<>();
        File[] files = files();
        Arrays.sort(files);
        if (files.length > MAX_FILES) {
            problem.accept("Only the first " + MAX_FILES + " objects are used. There are " + files.length + " in the folder.");
        }
        for (File file : Arrays.asList(files).subList(0, Math.min(files.length, MAX_FILES))) {
            String fullName = file.getName().toLowerCase(Locale.ROOT);
            String name = fullName.substring(0, fullName.lastIndexOf('.'));
            try {
                // The same name in both formats: the second keeps its ending.
                objects.put(objects.containsKey(name) ? fullName : name, read(file, maxSize));
            } catch (IOException | RuntimeException e) {
                problem.accept("Skipped object " + file.getName() + ": " + e.getMessage());
            }
        }
        try {
            return descriptions.applyTo(objects);
        } catch (BuildException e) {
            problem.accept(e.getMessage());
            return objects;
        }
    }

    /** Adds a .schem file. Never replaces an object the user already has. */
    public void save(String name, Clipboard clipboard) throws BuildException, IOException {
        Path target = folder.toPath().resolve(name + ".schem");
        BuildException taken = new BuildException("You already have an object called " + name + ". Pick another name.");
        if (Files.exists(target) || Files.exists(folder.toPath().resolve(name + ".schematic"))) {
            throw taken;
        }
        Files.createDirectories(folder.toPath());
        // Written elsewhere first, so a build never reads half a file.
        Path temporary = Files.createTempFile(folder.toPath(), name, ".tmp");
        try {
            try (ClipboardWriter writer = BuiltInClipboardFormat.SPONGE_V3_SCHEMATIC.getWriter(Files.newOutputStream(temporary))) {
                writer.write(clipboard);
            }
            Files.move(temporary, target);
        } catch (FileAlreadyExistsException e) {
            throw taken;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static SavedObject read(File file, int maxSize) throws IOException {
        if (file.length() > MAX_BYTES) {
            throw new IOException("the file is larger than " + MAX_BYTES / 1_000_000 + " MB");
        }
        ClipboardFormat format = ClipboardFormats.findByFile(file);
        if (format == null) {
            throw new IOException("it isn't a schematic WorldEdit can read");
        }
        Clipboard clipboard;
        try (ClipboardReader reader = format.getReader(Files.newInputStream(file.toPath()))) {
            clipboard = reader.read();
        }
        BlockVector3 min = clipboard.getMinimumPoint();
        BlockVector3 size = clipboard.getDimensions();
        if (size.x() > maxSize || size.y() > maxSize || size.z() > maxSize) {
            throw new IOException("it's bigger than " + maxSize + " blocks across");
        }
        List<SavedObject.Cell> cells = new ArrayList<>();
        // A large schematic would otherwise make a new string for every block.
        Map<BlockState, String> names = new HashMap<>();
        for (BlockVector3 point : clipboard.getRegion()) {
            BlockState state = clipboard.getBlock(point);
            if (!state.getBlockType().getMaterial().isAir()) {
                BlockVector3 at = point.subtract(min);
                cells.add(new SavedObject.Cell(at.x(), at.y(), at.z(), names.computeIfAbsent(state, BlockState::getAsString)));
            }
        }
        if (cells.isEmpty()) {
            throw new IOException("it's empty");
        }
        return new SavedObject(size.x(), size.y(), size.z(), cells);
    }
}
