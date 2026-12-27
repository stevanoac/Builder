package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.error.BuildException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Locale;

/** Today's requests and tokens for each model, kept in usage.yml so a restart doesn't reset them. */
public final class Usage {

    private final Path file;

    public Usage(File file) {
        this.file = file.toPath().toAbsolutePath();
    }

    /** Counts a request and returns the model's total for today. Writes to disk, so call it in the background. */
    public String add(String model, long tokens) {
        return add(model, tokens, LocalDate.now());
    }

    synchronized String add(String model, long tokens, LocalDate day) {
        YamlConfiguration yaml;
        try {
            yaml = YamlFile.read(file);
        } catch (BuildException e) {
            // Only totals, so starting over beats failing a build.
            yaml = new YamlConfiguration();
            yaml.options().pathSeparator('\0');
        }
        if (!day.toString().equals(yaml.getString("date"))) {
            for (String key : yaml.getKeys(false)) {
                yaml.set(key, null);
            }
            yaml.set("date", day.toString());
        }
        long requests = yaml.getLong("requests\0" + model) + 1;
        long total = yaml.getLong("tokens\0" + model) + tokens;
        yaml.set("requests\0" + model, requests);
        yaml.set("tokens\0" + model, total);
        String problem = "";
        try {
            Files.writeString(file, yaml.saveToString());
        } catch (IOException e) {
            problem = " Couldn't save this total: " + YamlFile.reason(e);
        }
        return String.format(Locale.US, "Today with %s: %d %s, %,d tokens.", model, requests,
                requests == 1 ? "request" : "requests", total) + problem;
    }
}
