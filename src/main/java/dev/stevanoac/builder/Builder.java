package dev.stevanoac.builder;

import dev.stevanoac.commando.Commando;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

public final class Builder extends JavaPlugin {

    private final Gemini gemini = new Gemini();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!new File(getDataFolder(), "keys.yml").exists()) {
            saveResource("keys.yml", false);
        }
        new Commando(this).register(new BuildCommand(this, gemini));
    }

    @Override
    public void onDisable() {
        gemini.close();
    }
}
