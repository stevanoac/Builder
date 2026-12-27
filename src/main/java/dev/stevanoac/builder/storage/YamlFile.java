package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.error.BuildException;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yaml.snakeyaml.error.MarkedYAMLException;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/** Reads a YAML file. Mistakes in it are reported by line only, because Bukkit's own message would repeat the text, such as an API key. */
public final class YamlFile {

    private YamlFile() {
    }

    /** Empty if the file doesn't exist. */
    public static YamlConfiguration read(Path file) throws BuildException {
        YamlConfiguration yaml = new YamlConfiguration();
        // Names may contain dots.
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

    static String reason(IOException e) {
        if (e instanceof CharacterCodingException) {
            return "it isn't saved as UTF-8 text.";
        }
        return e instanceof AccessDeniedException ? "access was denied." : e.getMessage();
    }
}
