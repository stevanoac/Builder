package dev.stevanoac.builder;

import dev.stevanoac.builder.ai.Designer;
import dev.stevanoac.builder.ai.Models;
import dev.stevanoac.builder.ai.provider.ChatGpt;
import dev.stevanoac.builder.ai.provider.ChatGptLogin;
import dev.stevanoac.builder.ai.provider.Gemini;
import dev.stevanoac.builder.ai.provider.ModelStream;
import dev.stevanoac.builder.command.BuildCommand;
import dev.stevanoac.builder.command.BuilderCommand;
import dev.stevanoac.builder.command.ModelName;
import dev.stevanoac.builder.command.ReferenceName;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.storage.Descriptions;
import dev.stevanoac.builder.storage.History;
import dev.stevanoac.builder.storage.ObjectFolder;
import dev.stevanoac.builder.storage.ReferenceFolder;
import dev.stevanoac.builder.storage.Usage;
import dev.stevanoac.builder.storage.YamlFile;
import dev.stevanoac.commando.Commando;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class Builder extends JavaPlugin {

    private final ModelStream stream = new ModelStream(Duration.ofMinutes(2), Duration.ofMinutes(10));
    private final Designer designer = new Designer();
    private ChatGptLogin login;
    private History history;
    private BuildCommand build;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        File keys = new File(getDataFolder(), "keys.yml");
        if (!keys.exists()) {
            saveResource("keys.yml", false);
        }

        login = new ChatGptLogin(getDataFolder().toPath().resolve("chatgpt.json"));
        ChatGpt chatGpt = new ChatGpt(stream, login);
        // Read for every build, so a new key works without a restart.
        Gemini gemini = new Gemini(stream, () -> YamlFile.read(keys.toPath()).getString("google", "").trim());
        Models models = new Models(this, gemini, chatGpt);
        File objectFolder = new File(getDataFolder(), "objects");
        objectFolder.mkdirs();
        Descriptions descriptions = new Descriptions(new File(getDataFolder(), "descriptions.yml"));
        ObjectFolder objects = new ObjectFolder(objectFolder, descriptions);
        File referenceFolder = new File(getDataFolder(), "references");
        referenceFolder.mkdirs();
        ReferenceFolder references = new ReferenceFolder(referenceFolder);
        history = new History(new File(getDataFolder(), "history"), getLogger()::warning);
        Usage usage = new Usage(new File(getDataFolder(), "usage.yml"));
        Set<UUID> debugging = new HashSet<>();
        build = new BuildCommand(this, models, designer, objects, references, history, usage, debugging);
        new Commando(this)
                .registerAdapter(ModelName.class, new ModelName.Adapter(models::all))
                .registerAdapter(ReferenceName.class, new ReferenceName.Adapter(references))
                .register(build,
                        new BuilderCommand(this, models, designer, objects, descriptions, references, login, gemini, chatGpt, usage, debugging));

        if (login.signedIn()) {
            Thread.startVirtualThread(() -> {
                try {
                    getLogger().info("ChatGPT models: " + String.join(", ", chatGpt.fetchModels()));
                } catch (BuildException | IOException e) {
                    getLogger().warning("Couldn't load ChatGPT's models: " + e.getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
    }

    @Override
    public void onDisable() {
        if (build != null) {
            build.close();
        }
        designer.close();
        stream.close();
        if (history != null) {
            history.close();
        }
        if (login != null) {
            login.close();
        }
    }
}
