package dev.stevanoac.builder;

import dev.stevanoac.builder.ai.Designer;
import dev.stevanoac.builder.ai.Models;
import dev.stevanoac.builder.ai.Service;
import dev.stevanoac.builder.ai.provider.ChatGpt;
import dev.stevanoac.builder.ai.provider.ChatGptLogin;
import dev.stevanoac.builder.ai.provider.Gemini;
import dev.stevanoac.builder.ai.provider.KeyProvider;
import dev.stevanoac.builder.ai.provider.ModelStream;
import dev.stevanoac.builder.ai.provider.Provider;
import dev.stevanoac.builder.command.BuildCommand;
import dev.stevanoac.builder.command.BuilderCommand;
import dev.stevanoac.builder.command.Debug;
import dev.stevanoac.builder.command.ModelName;
import dev.stevanoac.builder.command.ReferenceName;
import dev.stevanoac.builder.storage.Descriptions;
import dev.stevanoac.builder.storage.History;
import dev.stevanoac.builder.storage.ObjectFolder;
import dev.stevanoac.builder.storage.ReferenceFolder;
import dev.stevanoac.builder.storage.Usage;
import dev.stevanoac.builder.storage.YamlFile;
import dev.stevanoac.commando.Commando;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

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
        // Read for every build, so a new key works without a restart.
        Function<String, Gemini.Key> key = name -> () -> YamlFile.read(keys.toPath()).getString(name, "").trim();
        Map<Service, Provider> providers = new EnumMap<>(Map.of(
                Service.GEMINI, new Gemini(stream, key.apply("google")),
                Service.CHATGPT, new ChatGpt(stream, login)));
        for (Service service : List.of(Service.ANTHROPIC, Service.OPENAI, Service.OPENCODE)) {
            String name = service.name().toLowerCase(Locale.ROOT);
            providers.put(service, new KeyProvider(service, name, stream, key.apply(name)));
        }
        Models models = new Models(this, providers);
        File objectFolder = new File(getDataFolder(), "objects");
        objectFolder.mkdirs();
        Descriptions descriptions = new Descriptions(new File(getDataFolder(), "descriptions.yml"));
        ObjectFolder objects = new ObjectFolder(objectFolder, descriptions);
        File referenceFolder = new File(getDataFolder(), "references");
        referenceFolder.mkdirs();
        ReferenceFolder references = new ReferenceFolder(referenceFolder);
        history = new History(new File(getDataFolder(), "history"), getLogger()::warning);
        Usage usage = new Usage(new File(getDataFolder(), "usage.yml"));
        Debug debug = new Debug(this);
        build = new BuildCommand(this, models, designer, objects, references, history, usage, debug);
        new Commando(this)
                .registerAdapter(ModelName.class, new ModelName.Adapter(models::all))
                .registerAdapter(ReferenceName.class, new ReferenceName.Adapter(references))
                .register(build,
                        new BuilderCommand(this, models, designer, objects, descriptions, references, login, usage, debug));

        Thread.startVirtualThread(() -> {
            try {
                models.fetch().forEach(getLogger()::warning);
                if (isEnabled()) {
                    getServer().getScheduler().runTask(this, () -> getLogger().info("Models: " + String.join(", ", models.all())));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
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
