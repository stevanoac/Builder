package dev.stevanoac.builder.command;

import dev.stevanoac.builder.ai.Models;
import dev.stevanoac.builder.ai.provider.Provider;
import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.storage.ObjectFolder;
import dev.stevanoac.builder.storage.ReferenceFolder;
import dev.stevanoac.builder.storage.Usage;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.stream.Stream;

/** The /builder settings window. Shows whether keys are there, but never any part of them. */
final class SettingsWindow {

    /** What is filled in. {@code maxBlocks} is what the player typed, which may not be a number. */
    private record Values(String model, int maxSize, String maxBlocks, boolean debug) {}

    /** The same for every key, so not even its length shows. */
    private static final String DOTS = "●●●●●●●●";

    private final JavaPlugin plugin;
    private final Models models;
    private final Provider gemini, chatGpt;
    private final Usage usage;
    private final ObjectFolder objects;
    private final ReferenceFolder references;
    private final Set<UUID> debugging;
    private final Consumer<Player> signIn, signOut;

    SettingsWindow(JavaPlugin plugin, Models models, Provider gemini, Provider chatGpt, Usage usage, ObjectFolder objects,
                   ReferenceFolder references, Set<UUID> debugging, Consumer<Player> signIn, Consumer<Player> signOut) {
        this.plugin = plugin;
        this.models = models;
        this.gemini = gemini;
        this.chatGpt = chatGpt;
        this.usage = usage;
        this.objects = objects;
        this.references = references;
        this.debugging = debugging;
        this.signIn = signIn;
        this.signOut = signOut;
    }

    void open(Player player) {
        plugin.reloadConfig();
        FileConfiguration config = plugin.getConfig();
        show(player, new Values(models.current(), Math.clamp(config.getInt("max-size", 64), 1, BuildCommand.LARGEST),
                String.valueOf(Math.max(1, config.getLong("max-blocks", 100_000))), debugging.contains(player.getUniqueId())), null);
    }

    /** {@code notes} go at the top: a mistake to fix, or the results of a test. */
    private void show(Player player, Values values, Component notes) {
        Thread.startVirtualThread(() -> {
            String geminiProblem = problem(gemini), chatGptProblem = problem(chatGpt);
            String today = usage.today();
            int objectCount = objects.count(), referenceCount = references.names().size();
            onMainThread(player, () -> {
                List<DialogBody> body = new ArrayList<>();
                if (notes != null) {
                    body.add(DialogBody.plainMessage(notes, 300));
                }
                body.add(DialogBody.plainMessage(Component.text()
                        .append(status("Gemini", geminiProblem, "key added  " + DOTS)).appendNewline()
                        .append(status("ChatGPT", chatGptProblem, "signed in")).build(), 300));
                body.add(DialogBody.plainMessage(Component.text(today + "\nObjects: " + objectCount
                        + "   Reference folders: " + referenceCount, NamedTextColor.GRAY), 300));
                player.showDialog(dialog(player, values, body, chatGptProblem == null));
            });
        });
    }

    private Dialog dialog(Player player, Values values, List<DialogBody> body, boolean signedIn) {
        List<SingleOptionDialogInput.OptionEntry> options = choices(values.model).stream().map(model ->
                SingleOptionDialogInput.OptionEntry.create(model, Component.text(model), model.equals(values.model))).toList();
        List<ActionButton> buttons = List.of(
                button("Save", "Applies to the next build", player, answer -> save(player, answer)),
                button("Test connections", "Doesn't use any tokens", player, answer -> test(player, answer)),
                signedIn ? button("Sign out of ChatGPT", null, player, answer -> signOut.accept(player))
                        : button("Sign in to ChatGPT", "Builds then use your ChatGPT plan", player, answer -> signIn.accept(player)));
        return Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("Builder settings")).body(body).inputs(List.of(
                        DialogInput.singleOption("model", Component.text("Model"), options).width(300).build(),
                        DialogInput.numberRange("max_size", Component.text("Largest build, blocks per side"), 1, BuildCommand.LARGEST)
                                .step(1f).initial((float) values.maxSize).width(300).build(),
                        DialogInput.text("max_blocks", Component.text("Most blocks in one build")).width(300)
                                .maxLength(20).initial(values.maxBlocks).build(),
                        DialogInput.bool("debug", Component.text("Show build progress in my chat (debug)"))
                                .initial(values.debug).build())).build())
                .type(DialogType.multiAction(buttons).columns(1).exitAction(ActionButton.builder(Component.text("Close")).build()).build()));
    }

    /** Includes the current model, because config.yml may name one that isn't in its list. */
    private List<String> choices(String current) {
        return Stream.concat(models.all().stream(), Stream.of(current)).distinct().toList();
    }

    private ActionButton button(String label, String about, Player player, Consumer<Values> click) {
        ActionButton.Builder button = ActionButton.builder(Component.text(label)).width(200).action(DialogAction.customClick(
                (answer, who) -> onMainThread(player, () -> {
                    // They may have lost it since the window opened.
                    if (player.hasPermission("builder.admin")) {
                        click.accept(read(answer));
                    } else {
                        Chat.error(player, "You don't have permission to do that.");
                    }
                }), ClickCallback.Options.builder().build()));
        return (about == null ? button : button.tooltip(Component.text(about))).build();
    }

    private static Values read(DialogResponseView answer) {
        Float size = answer.getFloat("max_size");
        String blocks = answer.getText("max_blocks");
        return new Values(answer.getText("model"), size == null ? 0 : Math.round(size), blocks == null ? "" : blocks,
                Boolean.TRUE.equals(answer.getBoolean("debug")));
    }

    private void save(Player player, Values values) {
        long maxBlocks = number(values.maxBlocks);
        if (values.model == null || values.maxSize < 1 || values.maxSize > BuildCommand.LARGEST
                || !choices(models.current()).contains(values.model)) {
            Chat.error(player, "Those settings can't be used anymore. Open /builder settings again.");
            return;
        }
        if (maxBlocks < 1) {
            show(player, values, Component.text("Nothing is saved yet: most blocks has to be a whole number from 1 up.", NamedTextColor.RED));
            return;
        }
        FileConfiguration config;
        try {
            config = models.editable();
        } catch (BuildException e) {
            Chat.error(player, e.getMessage());
            return;
        }
        List<String> changes = new ArrayList<>();
        change(config, "model", config.getString("model"), values.model, changes);
        change(config, "max-size", config.getInt("max-size"), values.maxSize, changes);
        change(config, "max-blocks", config.getLong("max-blocks"), maxBlocks, changes);
        if (!changes.isEmpty()) {
            plugin.saveConfig();
            plugin.getLogger().info(player.getName() + " changed the settings: " + String.join(", ", changes));
        }
        UUID id = player.getUniqueId();
        if (values.debug ? debugging.add(id) : debugging.remove(id)) {
            changes.add("debug " + (values.debug ? "on" : "off"));
        }
        Chat.success(player, changes.isEmpty() ? "Nothing changed." : "Saved: " + String.join(", ", changes) + ".");
    }

    private static void change(FileConfiguration config, String name, Object old, Object now, List<String> changes) {
        if (!now.equals(old)) {
            config.set(name, now);
            changes.add(name + " " + now);
        }
    }

    /** The number in the text, or 0. People write 100,000 as well as 100000. */
    static long number(String text) {
        String digits = text.strip().replaceAll("(?<=\\d)[,. ](?=\\d{3}(\\D|$))", "");
        return digits.matches("\\d{1,18}") ? Long.parseLong(digits) : 0;
    }

    private void test(Player player, Values values) {
        Chat.info(player, "Testing the connections.");
        Thread.startVirtualThread(() -> {
            Component results = Component.text().append(result("Gemini", gemini)).appendNewline()
                    .append(result("ChatGPT", chatGpt)).build();
            onMainThread(player, () -> show(player, values, results));
        });
    }

    private Component result(String name, Provider provider) {
        String problem;
        try {
            provider.test();
            problem = null;
        } catch (BuildException | IOException e) {
            problem = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            problem = "The test was stopped.";
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Unexpected error while testing " + name, e);
            problem = "Something broke in the plugin. Details are in the console.";
        }
        plugin.getLogger().info("Tested " + name + ": " + (problem == null ? "it works" : problem));
        return problem == null ? Component.text("✔ " + name + " works", NamedTextColor.GREEN)
                : Component.text("✖ " + name + ": " + problem, NamedTextColor.RED);
    }

    private static TextComponent status(String name, String problem, String ready) {
        return Component.text().append(Component.text(name + "  ", NamedTextColor.WHITE))
                .append(problem == null ? Component.text(ready, NamedTextColor.GREEN) : Component.text(problem, NamedTextColor.GRAY)).build();
    }

    private static String problem(Provider provider) {
        try {
            provider.ready();
            return null;
        } catch (BuildException e) {
            return e.getMessage();
        }
    }

    private void onMainThread(Player player, Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) {
                    task.run();
                }
            });
        }
    }
}
