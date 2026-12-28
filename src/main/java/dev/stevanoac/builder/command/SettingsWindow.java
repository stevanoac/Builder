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
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.stream.Stream;

/** /builder settings, as a window to type in or as a chest to click in. Shows whether keys are there, but never any part of them. */
final class SettingsWindow {

    /** What is filled in. {@code maxBlocks} is what the player typed, which may not be a number. */
    private record Values(String model, int maxSize, String maxBlocks, boolean outline, boolean debug, boolean chest) {

        Values withModel(String model) {
            return new Values(model, maxSize, maxBlocks, outline, debug, chest);
        }

        Values withMaxSize(int maxSize) {
            return new Values(model, Math.clamp(maxSize, 1, BuildCommand.LARGEST), maxBlocks, outline, debug, chest);
        }

        Values withMaxBlocks(long maxBlocks) {
            return new Values(model, maxSize, String.valueOf(Math.max(1, maxBlocks)), outline, debug, chest);
        }

        Values withOutline(boolean outline) {
            return new Values(model, maxSize, maxBlocks, outline, debug, chest);
        }

        Values withDebug(boolean debug) {
            return new Values(model, maxSize, maxBlocks, outline, debug, chest);
        }

        Values withChest(boolean chest) {
            return new Values(model, maxSize, maxBlocks, outline, debug, chest);
        }
    }

    /** What can't be changed here. The problems are null if the connection is set up. */
    private record Status(String geminiProblem, String chatGptProblem, List<Component> about) {}

    /** The same for every key, so not even its length shows. */
    private static final String KEY_ADDED = "Key Added ●●●●●●●●";
    private static final String SIGNED_IN = "Signed In";
    private static final int ROW = 9;

    private final long started = System.nanoTime();
    private final JavaPlugin plugin;
    private final Models models;
    private final Provider gemini, chatGpt;
    private final Usage usage;
    private final ObjectFolder objects;
    private final ReferenceFolder references;
    private final Debug debugging;
    private final Consumer<Player> signIn, signOut;

    SettingsWindow(JavaPlugin plugin, Models models, Provider gemini, Provider chatGpt, Usage usage, ObjectFolder objects,
                   ReferenceFolder references, Debug debugging, Consumer<Player> signIn, Consumer<Player> signOut) {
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
                String.valueOf(Math.max(1, config.getLong("max-blocks", 100_000))), BuildCommand.outlines(config), debugging.on(player),
                inChest(config)), List.of());
    }

    private static boolean inChest(FileConfiguration config) {
        return "chest".equalsIgnoreCase(config.getString("settings-screen"));
    }

    /** {@code notes} are a mistake to fix, or the results of a test. */
    private void show(Player player, Values values, List<Component> notes) {
        Thread.startVirtualThread(() -> {
            Status status = new Status(problem(gemini), problem(chatGpt), about(values.model));
            onMainThread(player, () -> {
                // The screen in use, not the one that may be picked but isn't saved yet.
                if (inChest(plugin.getConfig())) {
                    ChestWindow window = new ChestWindow(5 * ROW, Component.text("Builder Settings"), null);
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
                connections(status)), 300));
        boolean signedIn = status.chatGptProblem == null;
        List<ActionButton> buttons = List.of(
                button(Component.text().append(Component.text("Model: ", NamedTextColor.WHITE)).append(Chat.model(values.model, Chat.AI))
                                .append(Component.text(" ▼", NamedTextColor.GRAY)).build(), "Pick one from a list", player, values, now -> pickModel(player, now)),
                button(Component.text("Save", Chat.GO), "Applies to the next build", player, values, now -> save(player, now)),
                button(Component.text("Test Connections", Chat.INFO), "Doesn't use any tokens", player, values, now -> test(player, now)),
                button(Component.text("About", Chat.INFO), "Your files and what the AI used", player, values, now -> showAbout(player, now, status)),
                signedIn ? button(Chat.text("Sign Out Of ChatGPT", Chat.STOP), "Builds can't use your plan until you sign in again", player, values,
                                now -> signOut.accept(player))
                        : button(Chat.text("Sign In To ChatGPT", Chat.GO), "Builds then use your ChatGPT plan", player, values, now -> signIn.accept(player)));
        return Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("Builder Settings", Chat.INFO)).body(body).inputs(List.of(
                        DialogInput.numberRange("max_size", Component.text("Largest Build, Blocks Per Side"), 1, BuildCommand.LARGEST)
                                .step(1f).initial((float) values.maxSize).width(300).build(),
                        DialogInput.text("max_blocks", Component.text("Most Blocks In One Build")).width(300)
                                .maxLength(20).initial(values.maxBlocks).build(),
                        DialogInput.bool("outline", Component.text("Show An Outline Before Placing"))
                                .initial(values.outline).build(),
                        DialogInput.bool("debug", Component.text("Show Build Progress In My Chat (Debug)"))
                                .initial(values.debug).build(),
                        DialogInput.bool("chest", Component.text("Show These Settings As A Chest Instead"))
                                .initial(values.chest).build())).build())
                .type(DialogType.multiAction(buttons).columns(1).exitAction(ActionButton.builder(Component.text("Close")).build()).build()));
    }

    private void showAbout(Player player, Values values, Status status) {
        ActionButton back = button(Component.text("Back", NamedTextColor.GRAY), "Keeps what you filled in", player, values,
                now -> show(player, values, List.of()));
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("About Builder", Chat.INFO)).body(List.of(DialogBody.plainMessage(
                        Component.join(JoinConfiguration.newlines(), status.about), 300))).build())
                .type(DialogType.notice(back))));
    }

    /** Reads files, so never call it on the main thread. */
    private List<Component> about(String model) {
        List<Component> lines = new ArrayList<>(List.of(section("Plugin"),
                fact("Version", plugin.getPluginMeta().getVersion()),
                fact("Running For", duration(Duration.ofNanos(System.nanoTime() - started))),
                Component.empty(), section("Files"),
                fact("Saved Objects", objects.count()),
                fact("Reference Folders", references.names().size()),
                fact("Reference Pictures", references.count(false)),
                fact("Reference Schematics", references.count(true)),
                Component.empty()));
        try {
            Usage.Summary used = usage.summary();
            lines.add(section(used.since().isEmpty() ? "Usage" : "Usage Since " + used.since()));
            lines.add(ChestWindow.value("Your Model", Chat.model(model, Chat.GO)));
            lines.add(ChestWindow.value("Most Used Model", used.models().isEmpty() ? Component.text("None Yet", NamedTextColor.GRAY)
                    : Chat.model(used.models().getFirst(), Chat.GO)));
            lines.add(fact("Models Used", used.models().size()));
            lines.add(fact("Requests", used.requests()));
            lines.add(fact("Tokens In", used.in()));
            lines.add(fact("Tokens Out", used.out()));
            lines.add(fact("Today", String.format(Locale.US, "%,d %s, %,d Tokens", used.requestsToday(),
                    used.requestsToday() == 1 ? "Request" : "Requests", used.tokensToday())));
        } catch (BuildException e) {
            lines.addAll(explained(section("Usage"), e.getMessage()));
        }
        return lines;
    }

    private static Component section(String name) {
        return Component.text(name, Chat.INFO, TextDecoration.BOLD);
    }

    private static Component fact(String name, long number) {
        return fact(name, String.format(Locale.US, "%,d", number));
    }

    private static Component fact(String name, String text) {
        return ChestWindow.value(name, Component.text(text, Chat.GO));
    }

    static String duration(Duration time) {
        return time.toDays() > 0 ? time.toDays() + "d " + time.toHoursPart() + "h"
                : time.toHours() > 0 ? time.toHours() + "h " + time.toMinutesPart() + "m" : time.toMinutes() + "m";
    }

    /** Minecraft has no dropdown, so this is a window of its own with a button for each model. */
    private void pickModel(Player player, Values values) {
        List<ActionButton> buttons = new ArrayList<>();
        for (String model : choices(values.model)) {
            boolean chosen = model.equals(values.model);
            buttons.add(button(Component.text().append(Component.text(chosen ? "✔ " : "", Chat.GO))
                            .append(Chat.model(model, chosen ? Chat.GO : NamedTextColor.WHITE)).build(),
                    chosen ? "Already selected" : provider(model), player, values,
                    now -> show(player, values.withModel(model), List.of())));
        }
        ActionButton back = button(Component.text("Back", NamedTextColor.GRAY), "Keep " + values.model, player, values, now -> show(player, values, List.of()));
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("Pick A Model", Chat.AI)).build())
                .type(DialogType.multiAction(buttons).columns(1).exitAction(back).build())));
    }

    private static String provider(String model) {
        return Models.isChatGpt(model) ? "Uses your ChatGPT plan" : "Uses your Gemini key";
    }

    private void fill(Player player, ChestWindow window, Values values, Status status, List<Component> notes) {
        Consumer<Values> change = now -> fill(player, window, now, status, notes);
        put(player, window, 10, item(Material.NETHER_STAR, Component.text("Model", Chat.AI), "The AI that designs your builds",
                List.of(value(Chat.model(values.model, Chat.GO))),
                ChestWindow.hint("Left Click", "Pick Another")), click -> pickModelInChest(player, values));
        put(player, window, 11, item(Material.SCAFFOLDING, Component.text("Largest Build", Chat.CHANGE), "Blocks along each side",
                        List.of(value(Component.text(values.maxSize, Chat.GO))),
                        ChestWindow.hint("Left Click", "+8"), ChestWindow.hint("Right Click", "-8"), ChestWindow.hint("Hold Shift", "1 At A Time")),
                click -> change.accept(values.withMaxSize(values.maxSize + step(click, 8, 1))));
        put(player, window, 12, item(Material.BRICKS, Component.text("Most Blocks", Chat.CHANGE), "Blocks in one whole build",
                        List.of(value(Component.text(String.format(Locale.US, "%,d", number(values.maxBlocks)), Chat.GO))),
                        ChestWindow.hint("Left Click", "+10,000"), ChestWindow.hint("Right Click", "-10,000"), ChestWindow.hint("Hold Shift", "1,000 At A Time")),
                click -> change.accept(values.withMaxBlocks(number(values.maxBlocks) + step(click, 10_000, 1_000))));
        put(player, window, 14, item(Material.STRUCTURE_VOID, Component.text("Outline", Chat.CHANGE), "Shows where a build will go before placing it",
                        List.of(value(onOff(values.outline))), ChestWindow.hint("Left Click", values.outline ? "Turn Off" : "Turn On")),
                click -> change.accept(values.withOutline(!values.outline)));
        put(player, window, 15, item(values.debug ? Material.LIME_DYE : Material.GRAY_DYE, Component.text("Debug", Chat.CHANGE),
                        "Shows build progress in your chat", List.of(value(onOff(values.debug))),
                        ChestWindow.hint("Left Click", values.debug ? "Turn Off" : "Turn On")),
                click -> change.accept(values.withDebug(!values.debug)));
        put(player, window, 16, item(Material.PAINTING, Component.text("Settings Screen", Chat.CHANGE), "The window lets you type numbers",
                        List.of(option("Chest", values.chest), option("Window", !values.chest)), ChestWindow.hint("Left Click", "Switch")),
                click -> change.accept(values.withChest(!values.chest)));
        boolean signedIn = status.chatGptProblem == null;
        List<Component> connections = new ArrayList<>(connections(status));
        if (!notes.isEmpty()) {
            connections.add(Component.empty());
            connections.addAll(notes);
        }
        put(player, window, 21, item(Material.ENDER_EYE, Component.text("Connections", Chat.INFO), "The services you can use",
                        connections, ChestWindow.hint("Left Click", "Test Them (Uses No Tokens)")),
                click -> {
                    // Changes made while it runs would be lost when the results open it again.
                    player.closeInventory();
                    test(player, values);
                });
        put(player, window, 22, item(signedIn ? Material.RED_DYE : Material.ENDER_PEARL,
                        signedIn ? Chat.text("Sign Out Of ChatGPT", Chat.STOP) : Chat.text("Sign In To ChatGPT", Chat.GO),
                        "Closes this without saving", List.of(), ChestWindow.hint("Left Click", signedIn ? "Sign Out" : "Sign In")),
                click -> {
                    player.closeInventory();
                    (signedIn ? signOut : signIn).accept(player);
                });
        put(player, window, 23, item(Material.BOOK, Component.text("About", Chat.INFO), "Your files and what the AI used", status.about), null);
        put(player, window, 30, item(Material.EMERALD, Component.text("Save", Chat.GO), "Applies to the next build", List.of(),
                ChestWindow.hint("Left Click", "Save And Close")), click -> {
            player.closeInventory();
            save(player, values);
        });
        put(player, window, 32, item(Material.BARRIER, Component.text("Close", Chat.STOP), "Changes nothing", List.of(),
                ChestWindow.hint("Left Click", "Close Without Saving")), click -> player.closeInventory());
    }

    private void pickModelInChest(Player player, Values values) {
        // shortcut: shows the first 45 models. Add pages if the services ever list more.
        List<String> choices = choices(values.model).stream().limit(5 * ROW).toList();
        ChestWindow window = new ChestWindow(6 * ROW, Component.text("Pick A Model"), null);
        for (int i = 0; i < choices.size(); i++) {
            String model = choices.get(i);
            boolean chosen = model.equals(values.model);
            ItemStack item = item(Models.isChatGpt(model) ? Material.ENDER_PEARL : Material.AMETHYST_SHARD,
                    Chat.model(model, chosen ? Chat.GO : NamedTextColor.WHITE), provider(model), List.of(),
                    chosen ? Component.text("✔ Already Selected", Chat.GO) : ChestWindow.hint("Left Click", "Select"));
            item.editMeta(meta -> meta.setEnchantmentGlintOverride(chosen));
            put(player, window, i, item, chosen ? null : click -> show(player, values.withModel(model), List.of()));
        }
        put(player, window, 5 * ROW, item(Material.ARROW, Component.text("Back"), "Keeps the model you had", List.of(),
                ChestWindow.hint("Left Click", "Go Back")), click -> show(player, values, List.of()));
        window.open(player);
    }

    /** Leaves out the gap around what isn't there. */
    private static ItemStack item(Material material, Component name, String description, List<Component> values, Component... hints) {
        List<Component> lines = new ArrayList<>(List.of(Chat.text(description, NamedTextColor.GRAY)));
        for (List<Component> part : List.of(values, List.of(hints))) {
            if (!part.isEmpty()) {
                lines.add(Component.empty());
                lines.addAll(part);
            }
        }
        return ChestWindow.named(material, name, lines.toArray(Component[]::new));
    }

    private static Component value(Component value) {
        return ChestWindow.value("Value", value);
    }

    /** One line of a list that shows every choice, with the chosen one lit up. */
    private static Component option(String name, boolean chosen) {
        return chosen ? Component.text("● " + name, Chat.GO) : Component.text("○ " + name, NamedTextColor.DARK_GRAY);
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
    private ActionButton button(Component label, String about, Player player, Values shown, Consumer<Values> click) {
        return ActionButton.builder(label).tooltip(Chat.text(about, NamedTextColor.WHITE)).width(260).action(DialogAction.customClick(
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
                Boolean.TRUE.equals(answer.getBoolean("outline")), Boolean.TRUE.equals(answer.getBoolean("debug")), Boolean.TRUE.equals(answer.getBoolean("chest")));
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
        change(config, "outline", BuildCommand.outlines(config), values.outline, changes);
        boolean otherScreen = inChest(config) != values.chest;
        if (otherScreen) {
            change(config, "settings-screen", null, values.chest ? "chest" : "window", changes);
        }
        if (!changes.isEmpty()) {
            plugin.saveConfig();
            plugin.getLogger().info(player.getName() + " changed the settings: " + String.join(", ", changes));
        }
        if (debugging.on(player) != values.debug) {
            debugging.set(player, values.debug);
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
            List<Component> results = new ArrayList<>(result("Gemini", gemini));
            results.addAll(result("ChatGPT", chatGpt));
            onMainThread(player, () -> show(player, values, results));
        });
    }

    private List<Component> result(String name, Provider provider) {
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
        return problem == null ? List.of(Chat.text("✔ " + name + " Works", Chat.GO))
                : explained(Chat.text("✖ " + name + " Doesn't Work", Chat.STOP), problem);
    }

    private static List<Component> connections(Status status) {
        List<Component> lines = new ArrayList<>(connection(false, status.geminiProblem, KEY_ADDED));
        lines.addAll(connection(true, status.chatGptProblem, SIGNED_IN));
        return lines;
    }

    private static List<Component> connection(boolean chatGpt, String problem, String ready) {
        var line = Component.text().append(Chat.provider(chatGpt)).append(Component.text(": ", NamedTextColor.WHITE));
        return problem == null ? List.of(line.append(Component.text(ready, Chat.GO)).build())
                : explained(line.append(Component.text("Not Connected", Chat.STOP)).build(), problem);
    }

    private static List<Component> explained(Component title, String problem) {
        return Stream.concat(Stream.of(title), ChestWindow.wrapped(problem).stream()).toList();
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
