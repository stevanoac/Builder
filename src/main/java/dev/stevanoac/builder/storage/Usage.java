package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.error.BuildException;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Locale;
import java.util.stream.Collectors;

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

    /** Every model's total for today. Reads from disk, so call it in the background. */
    public String today() {
        return today(LocalDate.now());
    }

    synchronized String today(LocalDate day) {
        try {
            YamlConfiguration yaml = YamlFile.read(file);
            ConfigurationSection tokens = yaml.getConfigurationSection("tokens");
            if (!day.toString().equals(yaml.getString("date")) || tokens == null) {
                return "Nothing used today.";
            }
            return tokens.getKeys(false).stream().map(model -> total(model, yaml.getLong("requests\0" + model), tokens.getLong(model)))
                    .collect(Collectors.joining("\n"));
        } catch (BuildException e) {
            return e.getMessage();
        }
    }

    private static String total(String model, long requests, long tokens) {
        return String.format(Locale.US, "Today with %s: %d %s, %,d tokens.", model, requests,
                requests == 1 ? "request" : "requests", tokens);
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
        return total(model, requests, total) + problem;
    }
}
