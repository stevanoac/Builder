package dev.stevanoac.builder;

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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.logging.Level;

@Command(name = "builder", permission = "builder.admin", console = true, description = "Builder settings")
final class BuilderCommand {

    private final JavaPlugin plugin;
    private final Models models;
    private final ObjectFolder objects;
    private final ChatGptLogin login;
    private final ChatGpt chatGpt;
    private final Set<UUID> debugging;

    BuilderCommand(JavaPlugin plugin, Models models, ObjectFolder objects, ChatGptLogin login, ChatGpt chatGpt, Set<UUID> debugging) {
        this.plugin = plugin;
        this.models = models;
        this.objects = objects;
        this.login = login;
        this.chatGpt = chatGpt;
        this.debugging = debugging;
    }

    @Default(console = true)
    public void menu(CommandSender sender) {
        Chat.help(sender, models.current());
    }

    @Help(command = "builder")
    public void help(CommandSender sender) {
        // Commando runs @Help handlers without checking the command's permission.
        if (!sender.hasPermission("builder.admin")) {
            Chat.error(sender, "You don't have permission to do that.");
            return;
        }
        menu(sender);
    }

    @Command(name = "model", description = "Switch model")
    public void model(CommandSender sender, ModelName name) {
        plugin.reloadConfig();
        plugin.getConfig().set("model", name.id());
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
        UUID id = player.getUniqueId();
        if (debugging.remove(id)) {
            Chat.info(player, "Debug off.");
        } else {
            debugging.add(id);
            Chat.info(player, "Debug on: build progress will show in your chat.");
        }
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
