package dev.stevanoac.builder;

import dev.stevanoac.commando.Commando;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class Builder extends JavaPlugin {

    private final Gemini gemini = new Gemini();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!new File(getDataFolder(), "keys.yml").exists()) {
            saveResource("keys.yml", false);
        }
        Set<UUID> debugging = new HashSet<>();
        new Commando(this)
                .registerAdapter(ModelName.class, new ModelName.Adapter(() -> {
                    reloadConfig();
                    return getConfig().getStringList("models");
                }))
                .register(new BuildCommand(this, gemini, debugging), new BuilderCommand(this, debugging));
    }

    @Override
    public void onDisable() {
        gemini.close();
    }
}
