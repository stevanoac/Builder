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
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.stream.Stream;

/** /builder settings, as a window to type in or as a chest to click in. Shows whether keys are there, but never any part of them. */
final class SettingsWindow {

    /** What is filled in. {@code maxBlocks} is what the player typed, which may not be a number. */
    private record Values(String model, int maxSize, String maxBlocks, boolean debug, boolean chest) {

        Values withModel(String model) {
            return new Values(model, maxSize, maxBlocks, debug, chest);
        }

        Values withMaxSize(int maxSize) {
            return new Values(model, Math.clamp(maxSize, 1, BuildCommand.LARGEST), maxBlocks, debug, chest);
        }

        Values withMaxBlocks(long maxBlocks) {
            return new Values(model, maxSize, String.valueOf(Math.max(1, maxBlocks)), debug, chest);
        }

        Values withDebug(boolean debug) {
            return new Values(model, maxSize, maxBlocks, debug, chest);
        }

        Values withChest(boolean chest) {
            return new Values(model, maxSize, maxBlocks, debug, chest);
        }
    }

    /** What can't be changed here. The problems are null if the connection is set up. */
    private record Status(String geminiProblem, String chatGptProblem, String today, int objects, int references) {}

    /** The same for every key, so not even its length shows. */
    private static final String KEY_ADDED = "key added  ●●●●●●●●";
    private static final String SIGNED_IN = "signed in";
    private static final int ROW = 9;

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
                String.valueOf(Math.max(1, config.getLong("max-blocks", 100_000))), debugging.contains(player.getUniqueId()),
                inChest(config)), List.of());
    }

    private static boolean inChest(FileConfiguration config) {
        return "chest".equalsIgnoreCase(config.getString("settings-screen"));
    }

    /** {@code notes} are a mistake to fix, or the results of a test. */
    private void show(Player player, Values values, List<Component> notes) {
        Thread.startVirtualThread(() -> {
            Status status = new Status(problem(gemini), problem(chatGpt), usage.today(), objects.count(), references.names().size());
            onMainThread(player, () -> {
                // The screen in use, not the one that may be picked but isn't saved yet.
                if (inChest(plugin.getConfig())) {
                    ChestWindow window = new ChestWindow(4 * ROW, Component.text("Builder settings"), null);
                    fill(player, window, values, status, notes);
                    window.open(player);
                } else {
                    player.showDialog(dialog(player, values, status, notes));
                }
            });
        });
    }

    private Dialog dialog(Player player, Values values, Status status, List<Component> notes) {
        List<DialogBody> body = new ArrayList<>();
        if (!notes.isEmpty()) {
            body.add(DialogBody.plainMessage(Component.join(JoinConfiguration.newlines(), notes), 300));
        }
        body.add(DialogBody.plainMessage(Component.join(JoinConfiguration.newlines(),
                status("Gemini", status.geminiProblem, KEY_ADDED), status("ChatGPT", status.chatGptProblem, SIGNED_IN)), 300));
        body.add(DialogBody.plainMessage(Component.text(status.today + "\nObjects: " + status.objects
                + "   Reference folders: " + status.references, NamedTextColor.GRAY), 300));
        boolean signedIn = status.chatGptProblem == null;
        List<ActionButton> buttons = List.of(
                button("Model: " + values.model + "  ▼", Chat.AI, "Pick one from a list", player, values, now -> pickModel(player, now)),
                button("Save", Chat.GO, "Applies to the next build", player, values, now -> save(player, now)),
                button("Test connections", Chat.INFO, "Doesn't use any tokens", player, values, now -> test(player, now)),
                signedIn ? button("Sign out of ChatGPT", Chat.STOP, "Builds can't use your plan until you sign in again", player, values,
                                now -> signOut.accept(player))
                        : button("Sign in to ChatGPT", Chat.GO, "Builds then use your ChatGPT plan", player, values, now -> signIn.accept(player)));
        return Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("Builder settings", Chat.INFO)).body(body).inputs(List.of(
                        DialogInput.numberRange("max_size", Component.text("Largest build, blocks per side"), 1, BuildCommand.LARGEST)
                                .step(1f).initial((float) values.maxSize).width(300).build(),
                        DialogInput.text("max_blocks", Component.text("Most blocks in one build")).width(300)
                                .maxLength(20).initial(values.maxBlocks).build(),
                        DialogInput.bool("debug", Component.text("Show build progress in my chat (debug)"))
                                .initial(values.debug).build(),
                        DialogInput.bool("chest", Component.text("Show these settings as a chest instead"))
                                .initial(values.chest).build())).build())
                .type(DialogType.multiAction(buttons).columns(1).exitAction(ActionButton.builder(Component.text("Close")).build()).build()));
    }

    /** Minecraft has no dropdown, so this is a window of its own with a button for each model. */
    private void pickModel(Player player, Values values) {
        List<ActionButton> buttons = new ArrayList<>();
        for (String model : choices(values.model)) {
            boolean chosen = model.equals(values.model);
            buttons.add(button((chosen ? "✔ " : "") + model, chosen ? Chat.GO : NamedTextColor.WHITE, provider(model), player, values,
                    now -> show(player, values.withModel(model), List.of())));
        }
        ActionButton back = button("Back", NamedTextColor.GRAY, "Keep " + values.model, player, values, now -> show(player, values, List.of()));
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("Pick a model", Chat.AI)).build())
                .type(DialogType.multiAction(buttons).columns(1).exitAction(back).build())));
    }

    private static String provider(String model) {
        return Models.isChatGpt(model) ? "Uses your ChatGPT plan" : "Uses your Gemini key";
    }

    private void fill(Player player, ChestWindow window, Values values, Status status, List<Component> notes) {
        Consumer<Values> change = now -> fill(player, window, now, status, notes);
        put(player, window, 10, ChestWindow.named(Material.NETHER_STAR, Component.text("Model", Chat.AI),
                Component.text(values.model, NamedTextColor.WHITE), Component.text("Click to pick another")), click -> pickModelInChest(player, values));
        put(player, window, 11, ChestWindow.named(Material.SCAFFOLDING, Component.text("Largest build", Chat.CHANGE),
                        Component.text(values.maxSize + " blocks per side", NamedTextColor.WHITE), Component.text("Left click: 8 more"),
                        Component.text("Right click: 8 less"), Component.text("Hold shift for 1 at a time")),
                click -> change.accept(values.withMaxSize(values.maxSize + step(click, 8, 1))));
        put(player, window, 12, ChestWindow.named(Material.BRICKS, Component.text("Most blocks in one build", Chat.CHANGE),
                        Component.text(String.format(Locale.US, "%,d blocks", number(values.maxBlocks)), NamedTextColor.WHITE),
                        Component.text("Left click: 10,000 more"), Component.text("Right click: 10,000 less"),
                        Component.text("Hold shift for 1,000 at a time")),
                click -> change.accept(values.withMaxBlocks(number(values.maxBlocks) + step(click, 10_000, 1_000))));
        put(player, window, 13, ChestWindow.named(values.debug ? Material.LIME_DYE : Material.GRAY_DYE, Component.text("Debug", Chat.CHANGE),
                        onOff(values.debug), Component.text("Shows build progress in your chat")),
                click -> change.accept(values.withDebug(!values.debug)));
        put(player, window, 14, ChestWindow.named(Material.PAINTING, Component.text("Settings screen", Chat.CHANGE),
                        Component.text(values.chest ? "Chest" : "Window", NamedTextColor.WHITE), Component.text("The window lets you type numbers")),
                click -> change.accept(values.withChest(!values.chest)));
        boolean signedIn = status.chatGptProblem == null;
        put(player, window, 15, ChestWindow.named(Material.ENDER_EYE, Component.text("Connections", Chat.INFO),
                Stream.concat(Stream.of(status("Gemini", status.geminiProblem, KEY_ADDED), status("ChatGPT", status.chatGptProblem, SIGNED_IN),
                        Component.text("Click to test them, without using tokens")), notes.stream()).toArray(Component[]::new)),
                click -> {
                    // Changes made while it runs would be lost when the results open it again.
                    player.closeInventory();
                    test(player, values);
                });
        put(player, window, 16, ChestWindow.named(signedIn ? Material.RED_DYE : Material.ENDER_PEARL,
                        signedIn ? Component.text("Sign out of ChatGPT", Chat.STOP) : Component.text("Sign in to ChatGPT", Chat.GO),
                        Component.text("Closes this without saving")),
                click -> {
                    player.closeInventory();
                    (signedIn ? signOut : signIn).accept(player);
                });
        put(player, window, 30, ChestWindow.named(Material.BOOK, Component.text("Today", Chat.INFO),
                Stream.concat(status.today.lines(), Stream.of("Objects: " + status.objects, "Reference folders: " + status.references))
                        .map(Component::text).toArray(Component[]::new)), null);
        put(player, window, 31, ChestWindow.named(Material.EMERALD, Component.text("Save", Chat.GO),
                Component.text("Applies to the next build"), Component.text("Closing the chest changes nothing")), click -> {
            player.closeInventory();
            save(player, values);
        });
        put(player, window, 32, ChestWindow.named(Material.BARRIER, Component.text("Close", Chat.STOP)), click -> player.closeInventory());
    }

    private void pickModelInChest(Player player, Values values) {
        // shortcut: shows the first 45 models. Add pages if the services ever list more.
        List<String> choices = choices(values.model).stream().limit(5 * ROW).toList();
        ChestWindow window = new ChestWindow(6 * ROW, Component.text("Pick a model"), null);
        for (int i = 0; i < choices.size(); i++) {
            String model = choices.get(i);
            boolean chosen = model.equals(values.model);
            put(player, window, i, ChestWindow.named(chosen ? Material.LIME_DYE : Models.isChatGpt(model) ? Material.ENDER_PEARL : Material.AMETHYST_SHARD,
                            Component.text(model, chosen ? Chat.GO : NamedTextColor.WHITE), Component.text(provider(model))),
                    click -> show(player, values.withModel(model), List.of()));
        }
        put(player, window, 5 * ROW, ChestWindow.named(Material.ARROW, Component.text("Back")), click -> show(player, values, List.of()));
        window.open(player);
    }

    /** They may have lost the permission since the window opened. */
    private static void put(Player player, ChestWindow window, int slot, ItemStack item, Consumer<ClickType> click) {
        window.put(slot, item, click == null ? null : type -> {
            if (allowed(player)) {
                click.accept(type);
            }
        });
    }

    private static int step(ClickType click, int normal, int small) {
        return (click.isShiftClick() ? small : normal) * (click.isRightClick() ? -1 : 1);
    }

    private static Component onOff(boolean on) {
        return on ? Component.text("On", Chat.GO) : Component.text("Off", Chat.STOP);
    }

    private static boolean allowed(Player player) {
        if (player.hasPermission("builder.admin")) {
            return true;
        }
        Chat.error(player, "You don't have permission to do that.");
        return false;
    }

    /** Includes the current model, because config.yml may name one that isn't in its list. */
    private List<String> choices(String current) {
        return Stream.concat(models.all().stream(), Stream.of(current)).distinct().toList();
    }

    /** {@code click} gets what is filled in now. {@code shown} has what the window can't send back, such as the model. */
    private ActionButton button(String label, TextColor colour, String about, Player player, Values shown, Consumer<Values> click) {
        return ActionButton.builder(Component.text(label, colour)).tooltip(Component.text(about)).width(240).action(DialogAction.customClick(
                (answer, who) -> onMainThread(player, () -> {
                    if (allowed(player)) {
                        click.accept(read(answer, shown));
                    }
                }), ClickCallback.Options.builder().build())).build();
    }

    private static Values read(DialogResponseView answer, Values shown) {
        Float size = answer.getFloat("max_size");
        String blocks = answer.getText("max_blocks");
        return new Values(shown.model, size == null ? shown.maxSize : Math.round(size), blocks == null ? shown.maxBlocks : blocks,
                Boolean.TRUE.equals(answer.getBoolean("debug")), Boolean.TRUE.equals(answer.getBoolean("chest")));
    }

    private void save(Player player, Values values) {
        long maxBlocks = number(values.maxBlocks);
        if (values.maxSize < 1 || values.maxSize > BuildCommand.LARGEST || !choices(models.current()).contains(values.model)) {
            Chat.error(player, "Those settings can't be used anymore. Open /builder settings again.");
            return;
        }
        if (maxBlocks < 1) {
            show(player, values, List.of(Component.text("Nothing is saved yet: most blocks has to be a whole number from 1 up.", Chat.STOP)));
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
        boolean otherScreen = inChest(config) != values.chest;
        if (otherScreen) {
            change(config, "settings-screen", null, values.chest ? "chest" : "window", changes);
        }
        if (!changes.isEmpty()) {
            plugin.saveConfig();
            plugin.getLogger().info(player.getName() + " changed the settings: " + String.join(", ", changes));
        }
        UUID id = player.getUniqueId();
        if (values.debug ? debugging.add(id) : debugging.remove(id)) {
            changes.add("debug " + (values.debug ? "on" : "off"));
        }
        Chat.success(player, changes.isEmpty() ? "Nothing changed." : "Saved: " + String.join(", ", changes) + ".");
        if (otherScreen) {
            open(player);
        }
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
            List<Component> results = List.of(result("Gemini", gemini), result("ChatGPT", chatGpt));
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
        return problem == null ? Component.text("✔ " + name + " works", Chat.GO)
                : Component.text("✖ " + name + ": " + problem, Chat.STOP);
    }

    private static TextComponent status(String name, String problem, String ready) {
        return Component.text().append(Component.text(name + "  ", NamedTextColor.WHITE))
                .append(problem == null ? Component.text(ready, Chat.GO) : Component.text(problem, NamedTextColor.GRAY)).build();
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
