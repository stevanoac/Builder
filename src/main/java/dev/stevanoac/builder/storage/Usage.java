package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.error.BuildException;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Requests and tokens for each model, today and since counting began, kept in usage.yml so a restart doesn't reset them. */
public final class Usage {

    private static final String ALL = "all-time\0";

    private final Path file;

    /** {@code models} has the most used one first. {@code since} is empty if nothing was counted yet. */
    public record Summary(String since, long requests, long in, long out, long requestsToday, long tokensToday, List<String> models) {}

    public Usage(File file) {
        this.file = file.toPath().toAbsolutePath();
    }

    /** Counts a request and returns the model's total for today. Writes to disk, so call it in the background. */
    public String add(String model, long in, long out) {
        return add(model, in, out, LocalDate.now());
    }

    /** Reads from disk, so call it in the background. */
    public Summary summary() throws BuildException {
        return summary(LocalDate.now());
    }

    synchronized Summary summary(LocalDate day) throws BuildException {
        YamlConfiguration yaml = read();
        boolean today = day.toString().equals(yaml.getString("date"));
        ConfigurationSection requests = yaml.getConfigurationSection(ALL + "requests");
        List<String> models = requests == null ? List.of() : requests.getKeys(false).stream()
                .sorted(Comparator.<String>comparingLong(requests::getLong).reversed()).toList();
        return new Summary(yaml.getString(ALL + "since", ""), sum(yaml, ALL + "requests"), sum(yaml, ALL + "in"), sum(yaml, ALL + "out"),
                today ? sum(yaml, "requests") : 0, today ? sum(yaml, "tokens") : 0, models);
    }

    /** Files from before all-time totals only have the last day, whose requests still count. Its tokens weren't split into in and out. */
    private YamlConfiguration read() throws BuildException {
        YamlConfiguration yaml = YamlFile.read(file);
        ConfigurationSection requests = yaml.getConfigurationSection("requests");
        if (requests != null && yaml.contains("date") && !yaml.contains(ALL + "since")) {
            yaml.set(ALL + "since", yaml.getString("date"));
            for (String model : requests.getKeys(false)) {
                yaml.set(ALL + "requests\0" + model, requests.getLong(model));
            }
        }
        return yaml;
    }

    private static long sum(YamlConfiguration yaml, String name) {
        ConfigurationSection models = yaml.getConfigurationSection(name);
        return models == null ? 0 : models.getKeys(false).stream().mapToLong(models::getLong).sum();
    }

    private static String total(String model, long requests, long tokens) {
        return String.format(Locale.US, "Today with %s: %d %s, %,d tokens.", model, requests,
                requests == 1 ? "request" : "requests", tokens);
    }

    synchronized String add(String model, long in, long out, LocalDate day) {
        YamlConfiguration yaml;
        try {
            yaml = read();
        } catch (BuildException e) {
            // Only totals, so starting over beats failing a build. The old file is kept for whoever wants to repair it.
            try {
                Files.move(file, file.resolveSibling("usage-broken.yml"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException stuck) {
                // Writing now could replace totals that are fine but can't be read right now.
                return "Couldn't count this request. " + e.getMessage();
            }
            yaml = new YamlConfiguration();
            yaml.options().pathSeparator('\0');
        }
        if (!day.toString().equals(yaml.getString("date"))) {
            for (String key : yaml.getKeys(false)) {
                if (!ALL.startsWith(key)) {
                    yaml.set(key, null);
                }
            }
            yaml.set("date", day.toString());
        }
        long requests = yaml.getLong("requests\0" + model) + 1;
        long total = yaml.getLong("tokens\0" + model) + in + out;
        yaml.set("requests\0" + model, requests);
        yaml.set("tokens\0" + model, total);
        if (!yaml.contains(ALL + "since")) {
            yaml.set(ALL + "since", day.toString());
        }
        yaml.set(ALL + "requests\0" + model, yaml.getLong(ALL + "requests\0" + model) + 1);
        yaml.set(ALL + "in\0" + model, yaml.getLong(ALL + "in\0" + model) + in);
        yaml.set(ALL + "out\0" + model, yaml.getLong(ALL + "out\0" + model) + out);
        String problem = "";
        try {
            // Written next to it first, so a crash halfway can't lose the totals.
            Path temporary = file.resolveSibling("usage.yml.tmp");
            Files.writeString(temporary, yaml.saveToString());
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            problem = " Couldn't save this total: " + YamlFile.reason(e);
        }
        return total(model, requests, total) + problem;
    }
}
