package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.error.BuildException;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yaml.snakeyaml.error.MarkedYAMLException;

import java.io.File;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

/** The user's descriptions.yml: what each object is, written by the AI or by the user. */
public final class Descriptions {

    private static final int MAX_LENGTH = 300;
    private static final List<String> HEADER = List.of(
            "What the AI is told about each of your objects. Change any description you like: yours are never overwritten.",
            "To have one written again, delete its entry and run /builder describe.");

    private final Path file;

    public Descriptions(File file) {
        this.file = file.toPath().toAbsolutePath();
    }

    /** The same objects, with their descriptions filled in. */
    synchronized Map<String, SavedObject> applyTo(Map<String, SavedObject> objects) throws BuildException {
        YamlConfiguration yaml = read();
        Map<String, SavedObject> described = new LinkedHashMap<>();
        objects.forEach((name, object) -> described.put(name, object.describedAs(oneLine(text(yaml.get(name))))));
        return described;
    }

    /** Objects that still need the AI: no description, or the AI's own is about an older version of the file. */
    public synchronized Map<String, SavedObject> missing(Map<String, SavedObject> objects) throws BuildException {
        YamlConfiguration yaml = read();
        Map<String, SavedObject> missing = new LinkedHashMap<>();
        objects.forEach((name, object) -> {
            if (needsAi(yaml.get(name), object)) {
                missing.put(name, object);
            }
        });
        return missing;
    }

    /** Saves the AI's descriptions, but never over something the user wrote in the meantime. */
    public synchronized void save(Map<String, SavedObject> objects, Map<String, String> written) throws BuildException {
        YamlConfiguration yaml = read();
        boolean isNew = yaml.getKeys(false).isEmpty() && yaml.options().getHeader().isEmpty();
        boolean changed = false;
        for (Map.Entry<String, String> entry : written.entrySet()) {
            String name = entry.getKey();
            SavedObject object = objects.get(name);
            String text = oneLine(entry.getValue());
            if (object == null || text.isEmpty() || !needsAi(yaml.get(name), object)) {
                continue;
            }
            ConfigurationSection section = yaml.getConfigurationSection(name);
            if (section == null) {
                List<String> comments = yaml.getComments(name);
                section = yaml.createSection(name);
                yaml.setComments(name, comments);
            }
            section.set("description", text);
            section.set("ai", hash(object) + "-" + hash(text));
            changed = true;
        }
        if (!changed) {
            return;
        }
        if (isNew) {
            yaml.options().setHeader(HEADER);
        }
        write(yaml.saveToString());
    }

    private static boolean needsAi(Object entry, SavedObject object) {
        String text = text(entry);
        if (text.isBlank()) {
            return true;
        }
        if (!(entry instanceof ConfigurationSection section)) {
            return false;
        }
        // The hash of the text as stored, so any edit makes it the user's.
        String[] ai = section.getString("ai", "").split("-", -1);
        return ai.length == 2 && ai[1].equals(hash(text)) && !ai[0].equals(hash(object));
    }

    /** A plain value instead of a section is the user's own text. */
    private static String text(Object entry) {
        if (entry instanceof ConfigurationSection section) {
            return section.getString("description", "");
        }
        return entry == null ? "" : entry.toString();
    }

    private static String oneLine(String text) {
        String line = text.replaceAll("(?U)\\s+", " ").strip();
        if (line.length() <= MAX_LENGTH) {
            return line;
        }
        int end = Character.isHighSurrogate(line.charAt(MAX_LENGTH - 1)) ? MAX_LENGTH - 1 : MAX_LENGTH;
        return line.substring(0, end).strip();
    }

    private static String hash(SavedObject object) {
        StringBuilder all = new StringBuilder()
                .append(object.sizeX()).append(',').append(object.sizeY()).append(',').append(object.sizeZ());
        for (SavedObject.Cell cell : object.cells()) {
            all.append(';').append(cell.x()).append(',').append(cell.y()).append(',').append(cell.z())
                    .append(',').append(cell.block());
        }
        return hash(all.toString());
    }

    private static String hash(String text) {
        CRC32 crc = new CRC32();
        crc.update(text.getBytes(StandardCharsets.UTF_8));
        return Long.toHexString(crc.getValue());
    }

    private YamlConfiguration read() throws BuildException {
        YamlConfiguration yaml = new YamlConfiguration();
        // Object names may contain dots.
        yaml.options().pathSeparator('\0');
        yaml.options().width(Integer.MAX_VALUE);
        try {
            // Unlike yaml.load, this refuses text that isn't UTF-8 instead of garbling it.
            yaml.loadFromString(Files.readString(file).replaceFirst("^\uFEFF", ""));
        } catch (NoSuchFileException e) {
            return yaml;
        } catch (IOException e) {
            throw new BuildException("Couldn't read " + file.getFileName() + ": " + reason(e));
        } catch (InvalidConfigurationException e) {
            String line = e.getCause() instanceof MarkedYAMLException marked && marked.getProblemMark() != null
                    ? " on line " + (marked.getProblemMark().getLine() + 1) : "";
            throw new BuildException(file.getFileName() + " has a mistake" + line + ". Fix it, then try again.");
        }
        return yaml;
    }

    private void write(String contents) throws BuildException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(temporary, contents);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new BuildException("Couldn't save " + file.getFileName() + ": " + reason(e));
        }
    }

    private static String reason(IOException e) {
        if (e instanceof CharacterCodingException) {
            return "it isn't saved as UTF-8 text.";
        }
        return e instanceof AccessDeniedException ? "access was denied." : e.getMessage();
    }
}
