package dev.stevanoac.builder;

import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.stream.Stream;

/** Which models can be used, and who provides each one. */
final class Models {

    private final JavaPlugin plugin;
    private final Gemini gemini;
    private final ChatGpt chatGpt;

    Models(JavaPlugin plugin, Gemini gemini, ChatGpt chatGpt) {
        this.plugin = plugin;
        this.gemini = gemini;
        this.chatGpt = chatGpt;
    }

    /** The config is read every time, so edits work without a restart. */
    String current() {
        plugin.reloadConfig();
        return plugin.getConfig().getString("model", "gemini-3.8-flash");
    }

    /** Models from config.yml, then the ones the signed-in ChatGPT account offers. */
    List<String> all() {
        plugin.reloadConfig();
        return Stream.concat(plugin.getConfig().getStringList("models").stream(), chatGpt.models().stream())
                .distinct().toList();
    }

    Provider provider(String model) {
        return isChatGpt(model) ? chatGpt : gemini;
    }

    static boolean isChatGpt(String model) {
        return !model.startsWith("gemini");
    }
}
