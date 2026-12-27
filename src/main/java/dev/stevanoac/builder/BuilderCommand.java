package dev.stevanoac.builder;

import dev.stevanoac.commando.annotation.Command;
import dev.stevanoac.commando.annotation.Default;
import dev.stevanoac.commando.annotation.Help;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;
import java.util.UUID;

@Command(name = "builder", permission = "builder.admin", console = true, description = "Builder settings")
final class BuilderCommand {

    private final JavaPlugin plugin;
    private final Set<UUID> debugging;

    BuilderCommand(JavaPlugin plugin, Set<UUID> debugging) {
        this.plugin = plugin;
        this.debugging = debugging;
    }

    @Default(console = true)
    public void menu(CommandSender sender) {
        plugin.reloadConfig();
        Chat.help(sender, currentModel());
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
        plugin.reloadConfig();
        Chat.models(sender, plugin.getConfig().getStringList("models"), currentModel());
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

    private String currentModel() {
        return plugin.getConfig().getString("model", "gemini-3.8-flash");
    }
}
