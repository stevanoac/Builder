package dev.stevanoac.builder.ai;

import dev.stevanoac.builder.ai.provider.Provider;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.storage.YamlFile;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Which models can be used, and who provides each one. */
public final class Models {

    private final JavaPlugin plugin;
    private final Map<Service, Provider> providers;

    public Models(JavaPlugin plugin, Map<Service, Provider> providers) {
        this.plugin = plugin;
        this.providers = providers;
    }

    /** The settings, to change and save. Fails if the file has a mistake, because saving would then wipe everything in it. */
    public FileConfiguration editable() throws BuildException {
        YamlFile.read(plugin.getDataFolder().toPath().resolve("config.yml"));
        plugin.reloadConfig();
        return plugin.getConfig();
    }

    /** The config is read every time, so edits work without a restart. */
    public String current() {
        plugin.reloadConfig();
        return plugin.getConfig().getString("model", "gemini-3.8-flash");
    }

    /** Models from config.yml, then the ones the other accounts offer. */
    public List<String> all() {
        plugin.reloadConfig();
        return Stream.concat(plugin.getConfig().getStringList("models").stream(), providers.values().stream().flatMap(provider -> provider.models().stream()))
                .distinct().toList();
    }

    public Provider provider(String model) {
        return provider(Service.of(model));
    }

    public Provider provider(Service service) {
        return providers.get(service);
    }

    /** Loads every account's models again and returns what went wrong. Blocks. */
    public List<String> fetch() throws InterruptedException {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<Service, Provider> entry : providers.entrySet()) {
            try {
                entry.getValue().fetchModels();
            } catch (BuildException | IOException e) {
                problems.add("Couldn't load " + entry.getKey().title + "'s models: " + e.getMessage());
            }
        }
        return problems;
    }
}
