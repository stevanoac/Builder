package dev.stevanoac.builder.command;

import dev.stevanoac.builder.ai.Designer;
import dev.stevanoac.builder.ai.Models;
import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.provider.ChatGpt;
import dev.stevanoac.builder.ai.provider.ChatGptLogin;
import dev.stevanoac.builder.ai.provider.Gemini;
import dev.stevanoac.builder.ai.request.DescribeRequest;
import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.storage.Descriptions;
import dev.stevanoac.builder.storage.ObjectFolder;
import dev.stevanoac.builder.storage.ReferenceFolder;
import dev.stevanoac.builder.storage.Usage;
import dev.stevanoac.commando.annotation.Command;
import dev.stevanoac.commando.annotation.Default;
import dev.stevanoac.commando.annotation.Help;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.logging.Level;

@Command(name = "builder", permission = "builder.admin", console = true, description = "Builder settings")
public final class BuilderCommand {

    // Two drawings each. Few enough that the model still looks closely at every one.
    private static final int PER_REQUEST = 8;

    private final JavaPlugin plugin;
    private final Models models;
    private final Designer designer;
    private final ObjectFolder objects;
    private final Descriptions descriptions;
    private final AtomicBoolean describing = new AtomicBoolean();
    private final ChatGptLogin login;
    private final ChatGpt chatGpt;
    private final Usage usage;
    private final Debug debug;
    private final SettingsWindow settings;

    public BuilderCommand(JavaPlugin plugin, Models models, Designer designer, ObjectFolder objects, Descriptions descriptions,
                   ReferenceFolder references, ChatGptLogin login, Gemini gemini, ChatGpt chatGpt, Usage usage, Debug debug) {
        this.plugin = plugin;
        this.models = models;
        this.designer = designer;
        this.objects = objects;
        this.descriptions = descriptions;
        this.login = login;
        this.chatGpt = chatGpt;
        this.usage = usage;
        this.debug = debug;
        settings = new SettingsWindow(plugin, models, gemini, chatGpt, usage, objects, references, debug, this::login, this::logout);
    }

    @Default(console = true)
    public void menu(CommandSender sender) {
        help(sender, 1);
    }

    // Commando only uses this number to suggest page numbers. It counts its own entries,
    // so it suggests a page 5 too, which shows the last page.
    @Help(command = "builder", entriesPerPage = 2)
    public void help(CommandSender sender, int page) {
        // Commando runs @Help handlers without checking the command's permission.
        if (!sender.hasPermission("builder.admin")) {
            Chat.error(sender, "You don't have permission to do that.");
            return;
        }
        Chat.help(sender, "builder", page, true, models.current());
    }

    @Command(name = "settings", description = "Open the settings window")
    public void settings(Player player) {
        settings.open(player);
    }

    @Command(name = "model", description = "Switch model")
    public void model(CommandSender sender, ModelName name) {
        try {
            models.editable().set("model", name.id());
        } catch (BuildException e) {
            Chat.error(sender, e.getMessage());
            return;
        }
        plugin.saveConfig();
        Chat.success(sender, "Model set to " + name.id() + ". It applies to the next build.");
        plugin.getLogger().info(sender.getName() + " changed the model to " + name.id());
    }

    @Command(name = "models", description = "List models")
    public void models(CommandSender sender) {
        // Fetched again each time, because the account's models can change.
        inBackground(() -> {
            String problem = null;
            try {
                chatGpt.fetchModels();
            } catch (BuildException | IOException e) {
                problem = "Couldn't load ChatGPT's models: " + e.getMessage();
                plugin.getLogger().warning(problem);
            }
            String error = problem;
            onMainThread(() -> {
                Chat.models(sender, models.all(), models.current());
                if (error != null) {
                    Chat.error(sender, error);
                } else if (login.signedIn()) {
                    Chat.manageUsage(sender);
                }
            });
        });
    }

    @Command(name = "objects", description = "List your own objects")
    public void objects(CommandSender sender) {
        plugin.reloadConfig();
        int maxSize = Math.clamp(plugin.getConfig().getInt("max-size", 64), 1, 256);
        inBackground(() -> {
            List<String> problems = new ArrayList<>();
            Map<String, SavedObject> found = objects.load(maxSize, problems::add);
            onMainThread(() -> {
                Chat.objects(sender, found);
                problems.forEach(problem -> Chat.error(sender, problem));
            });
        });
    }

    @Command(name = "describe", description = "Let the AI describe your objects")
    public void describe(CommandSender sender) {
        if (!describing.compareAndSet(false, true)) {
            Chat.info(sender, "Already describing your objects.");
            return;
        }
        String model = models.current();
        plugin.reloadConfig();
        int maxSize = Math.clamp(plugin.getConfig().getInt("max-size", 64), 1, 256);
        inBackground(() -> {
            try {
                describe(sender, model, maxSize);
            } catch (BuildException e) {
                tell(sender, Chat::error, e.getMessage());
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "Unexpected error while describing objects", e);
                tell(sender, Chat::error, "Something broke in the plugin: " + e + ". Details are in the console.");
            } finally {
                describing.set(false);
            }
        });
    }

    private void describe(CommandSender sender, String model, int maxSize) throws BuildException {
        // Stops here if the file has a mistake. Loading would only mention it and go on.
        descriptions.missing(Map.of());
        Map<String, SavedObject> found = objects.load(maxSize, problem -> tell(sender, Chat::error, problem));
        List<Map.Entry<String, SavedObject>> missing = List.copyOf(descriptions.missing(found).entrySet());
        if (missing.isEmpty()) {
            tell(sender, Chat::info, found.isEmpty() ? "No objects yet. Put .schem or .schematic files in plugins/Builder/objects."
                    : "All " + found.size() + " objects have a description. You can change them in plugins/Builder/descriptions.yml.");
            return;
        }
        tell(sender, Chat::info, "Sending drawings of " + count(missing.size()) + " to " + model
                + (Models.isChatGpt(model) ? ", using your ChatGPT plan" : "") + ". This can take a few minutes.");
        int saved = 0;
        for (int start = 0; start < missing.size(); start += PER_REQUEST) {
            DescribeRequest request = new DescribeRequest(model, missing.subList(start, Math.min(start + PER_REQUEST, missing.size()))
                    .stream().map(entry -> new DescribeRequest.Item(entry.getKey(), entry.getValue(),
                            entry.getValue().drawings(BuildCommand::colour))).toList());
            try {
                Map<String, String> written = request.parse(designer.design(models.provider(model), request,
                        progress(model), line -> tell(sender, Chat::info, line)).join());
                // Saved after every request, so a failure later on doesn't waste the ones before it.
                descriptions.save(found, written);
                saved += written.size();
            } catch (CompletionException e) {
                String reason = e.getCause() instanceof BuildException cause ? cause.getMessage() : e.toString();
                throw new BuildException(reason + (saved == 0 ? "" : " The first " + saved + " descriptions are saved.")
                        + " Run /builder describe again to continue.");
            }
            if (start + PER_REQUEST < missing.size()) {
                tell(sender, Chat::info, "Described " + saved + " of " + missing.size() + ".");
            }
        }
        tell(sender, Chat::success, "Described " + count(saved) + ". See them with /builder objects, or change them in plugins/Builder/descriptions.yml."
                + (saved < missing.size() ? " The model skipped " + (missing.size() - saved) + ": run it again for those." : ""));
    }

    private Progress progress(String model) {
        return new Progress() {
            @Override
            public void accept(String line) {
                plugin.getLogger().info(line);
            }

            @Override
            public void used(long in, long out) {
                accept(usage.add(model, in, out));
            }
        };
    }

    private static String count(int objects) {
        return objects == 1 ? "1 object" : objects + " objects";
    }

    /** Logs to the console and tells the sender. Safe from any thread. */
    private void tell(CommandSender sender, BiConsumer<CommandSender, String> kind, String message) {
        if (sender instanceof Player) {
            plugin.getLogger().info(message);
        }
        onMainThread(() -> kind.accept(sender, message));
    }

    @Command(name = "login", description = "Use your ChatGPT plan")
    public void login(Player player) {
        ChatGptLogin.Attempt attempt;
        try {
            attempt = login.start();
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Couldn't start the ChatGPT sign-in", e);
            Chat.error(player, "Couldn't start the sign-in: " + e.getMessage());
            return;
        }
        Chat.login(player, attempt.url());
        attempt.result().whenComplete((email, error) -> onMainThread(() -> {
            if (error != null) {
                Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                plugin.getLogger().warning("ChatGPT sign-in failed: " + cause.getMessage());
                Chat.error(player, cause.getMessage());
                return;
            }
            plugin.getLogger().info(player.getName() + " signed in to ChatGPT");
            Chat.success(player, "Signed in as " + email + ". You're using your ChatGPT plan, so pick a model:");
            models(player);
        }));
    }

    @Command(name = "logout", description = "Sign out of ChatGPT")
    public void logout(CommandSender sender) {
        inBackground(() -> {
            String problem = null;
            try {
                if (!login.signOut()) {
                    problem = "OpenAI didn't confirm it";
                }
            } catch (IOException e) {
                problem = e.getMessage();
            }
            String error = problem;
            onMainThread(() -> {
                if (error == null) {
                    Chat.success(sender, "Signed out of ChatGPT.");
                } else {
                    Chat.error(sender, "Signed out here, but not confirmed by OpenAI (" + error
                            + "). You can also disconnect Builder in ChatGPT's settings.");
                }
            });
        });
    }

    @Command(name = "debug", description = "Toggle build progress messages")
    public void debug(Player player) {
        debug.set(player, !debug.on(player));
        Chat.info(player, debug.on(player) ? "Debug on: build progress will show in your chat, also after a restart." : "Debug off.");
    }

    private interface Task {
        void run() throws InterruptedException;
    }

    private static void inBackground(Task task) {
        Thread.startVirtualThread(() -> {
            try {
                task.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void onMainThread(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}
