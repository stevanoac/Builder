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

    private enum Page {
        BUILDING("Building", "Model, limits and outline", Material.BRICKS),
        DISPLAY("Display", "Debug and how the settings look", Material.PAINTING),
        CONNECTIONS("Connections", "Gemini and ChatGPT", Material.ENDER_EYE),
        ABOUT("About", "Your files and what the AI used", Material.BOOK);

        final String title, about;
        final Material icon;

        Page(String title, String about, Material icon) {
            this.title = title;
            this.about = about;
            this.icon = icon;
        }
    }

    /** What is filled in, and the open page: null for the window's list of pages. {@code maxBlocks} is what the player typed, which may not be a number. */
    private record Values(Page page, String model, int maxSize, String maxBlocks, boolean outline, boolean debug, boolean chest) {

        Values withPage(Page page) {
            return new Values(page, model, maxSize, maxBlocks, outline, debug, chest);
        }

        Values withModel(String model) {
            return new Values(page, model, maxSize, maxBlocks, outline, debug, chest);
        }

        Values withMaxSize(int maxSize) {
            return new Values(page, model, Math.clamp(maxSize, 1, BuildCommand.LARGEST), maxBlocks, outline, debug, chest);
        }

        Values withMaxBlocks(long maxBlocks) {
            return new Values(page, model, maxSize, String.valueOf(Math.max(1, maxBlocks)), outline, debug, chest);
        }

        Values withOutline(boolean outline) {
            return new Values(page, model, maxSize, maxBlocks, outline, debug, chest);
        }

        Values withDebug(boolean debug) {
            return new Values(page, model, maxSize, maxBlocks, outline, debug, chest);
        }

        Values withChest(boolean chest) {
            return new Values(page, model, maxSize, maxBlocks, outline, debug, chest);
        }
    }

    /** One page of the model list each. */
    private enum Service {
        GEMINI(Chat.provider(false), "Uses your Gemini key", Material.AMETHYST_SHARD, "Add models under 'models' in config.yml"),
        // shortcut: only a placeholder, until Claude can be used.
        ANTHROPIC(Chat.ANTHROPIC, "Claude models", Material.ORANGE_DYE, "Claude can't be used yet"),
        CHATGPT(Chat.provider(true), "Uses your ChatGPT plan", Material.ENDER_PEARL, "Sign in to ChatGPT to see its models");

        final Component title;
        final String about, whenEmpty;
        final Material icon;

        Service(Component title, String about, Material icon, String whenEmpty) {
            this.title = title;
            this.about = about;
            this.icon = icon;
            this.whenEmpty = whenEmpty;
        }

        static Service of(String model) {
            return Models.isChatGpt(model) ? CHATGPT : GEMINI;
        }
    }

    /** One subject on the About page. */
    private record Topic(String title, String about, Material icon, List<Component> facts) {}

    /** What can't be changed here. The problems are null if the connection is set up. */
    private record Status(String geminiProblem, String chatGptProblem, List<Topic> about) {}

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
        show(player, new Values(inChest(config) ? Page.BUILDING : null, models.current(), Math.clamp(config.getInt("max-size", 64), 1, BuildCommand.LARGEST),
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
                    ChestWindow window = new ChestWindow(6 * ROW, Component.text("Builder Settings"), null);
                    // The look may have been switched since, and only the window has a list of pages.
                    fill(player, window, values.page == null ? values.withPage(Page.BUILDING) : values, status, notes);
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
            body.add(message(notes));
        }
        List<DialogInput> inputs = new ArrayList<>();
        List<ActionButton> buttons = new ArrayList<>();
        switch (values.page) {
            case null -> {
                body.add(message(List.of(Component.text("Nothing changes until you save.", NamedTextColor.GRAY))));
                for (Page page : Page.values()) {
                    buttons.add(button(Component.text(page.title, NamedTextColor.WHITE), page.about, player, values,
                            now -> show(player, now.withPage(page), List.of())));
                }
            }
            case BUILDING -> {
                inputs.add(DialogInput.numberRange("max_size", Component.text("Largest Build, Blocks Per Side"), 1, BuildCommand.LARGEST)
                        .step(1f).initial((float) values.maxSize).width(300).build());
                inputs.add(DialogInput.text("max_blocks", Component.text("Most Blocks In One Build")).width(300)
                        .maxLength(20).initial(values.maxBlocks).build());
                inputs.add(DialogInput.bool("outline", Component.text("Show An Outline Before Placing")).initial(values.outline).build());
                buttons.add(button(Component.text().append(Component.text("Model: ", NamedTextColor.WHITE)).append(Chat.model(values.model, Chat.AI))
                        .append(Component.text(" ▼", NamedTextColor.GRAY)).build(), "Pick one from a list", player, values, now -> pickModel(player, now, Service.of(now.model))));
            }
            case DISPLAY -> {
                inputs.add(DialogInput.bool("debug", Component.text("Show Build Progress In My Chat (Debug)")).initial(values.debug).build());
                inputs.add(DialogInput.bool("chest", Component.text("Show These Settings As A Chest Instead")).initial(values.chest).build());
            }
            case CONNECTIONS -> {
                List<Component> lines = new ArrayList<>(connection(false, status.geminiProblem, KEY_ADDED));
                lines.addAll(connection(true, status.chatGptProblem, SIGNED_IN));
                body.add(message(lines));
                buttons.add(button(Component.text("Test Connections", Chat.INFO), "Doesn't use any tokens", player, values, now -> test(player, now)));
                buttons.add(status.chatGptProblem == null
                        ? button(Chat.text("Sign Out Of ChatGPT", Chat.STOP), "Closes this without saving", player, values, now -> signOut.accept(player))
                        : button(Chat.text("Sign In To ChatGPT", Chat.GO), "Closes this without saving", player, values, now -> signIn.accept(player)));
            }
            case ABOUT -> status.about.forEach(topic -> body.add(message(Stream.concat(
                    Stream.of(Component.text(topic.title, Chat.INFO, TextDecoration.BOLD)), topic.facts.stream()).toList())));
        }
        if (values.page == null || !inputs.isEmpty()) {
            buttons.add(button(Component.text("Save", Chat.GO), "Applies to the next build", player, values, now -> save(player, now)));
        }
        ActionButton exit = values.page == null ? ActionButton.builder(Component.text("Close")).build()
                : button(Component.text("Back", NamedTextColor.GRAY), "Keeps what you filled in", player, values,
                        now -> show(player, now.withPage(null), List.of()));
        return Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text(values.page == null ? "Builder Settings" : values.page.title, Chat.INFO))
                        .body(body).inputs(inputs).build())
                // A window needs at least one button besides the one that leaves it.
                .type(buttons.isEmpty() ? DialogType.notice(exit) : DialogType.multiAction(buttons).columns(1).exitAction(exit).build()));
    }

    private static DialogBody message(List<Component> lines) {
        return DialogBody.plainMessage(Component.join(JoinConfiguration.newlines(), lines), 300);
    }

    /** Reads files, so never call it on the main thread. */
    private List<Topic> about(String model) {
        List<Topic> topics = new ArrayList<>(List.of(
                new Topic("Plugin", "What is running", Material.COMMAND_BLOCK, List.of(
                        fact("Version", plugin.getPluginMeta().getVersion()),
                        fact("Running For", duration(Duration.ofNanos(System.nanoTime() - started))))),
                new Topic("Saved Objects", "Your schematics that the AI can use in builds", Material.CHEST, List.of(
                        fact("Objects", objects.count()))),
                new Topic("References", "Your examples for /build --ref", Material.PAINTING, List.of(
                        fact("Folders", references.names().size()),
                        fact("Pictures", references.count(false)),
                        fact("Schematics", references.count(true))))));
        try {
            Usage.Summary used = usage.summary();
            String since = used.since().isEmpty() ? "" : " since " + used.since();
            topics.add(new Topic("Models", "Which AI designed your builds" + since, Material.NETHER_STAR, List.of(
                    ChestWindow.value("Your Model", Chat.model(model, Chat.GO)),
                    ChestWindow.value("Most Used", used.models().isEmpty() ? Component.text("None Yet", NamedTextColor.GRAY)
                            : Chat.model(used.models().getFirst(), Chat.GO)),
                    fact("Models Used", used.models().size()))));
            topics.add(new Topic("Requests", "Times the AI was asked something" + since, Material.WRITABLE_BOOK, List.of(
                    fact("Today", used.requestsToday()),
                    fact("In Total", used.requests()))));
            topics.add(new Topic("Tokens", "What the AI read and wrote" + since, Material.GOLD_NUGGET, List.of(
                    fact("Today", used.tokensToday()),
                    fact("Total In", used.in()),
                    fact("Total Out", used.out()))));
        } catch (BuildException e) {
            topics.add(new Topic("Usage", "What the AI has used", Material.BARRIER, ChestWindow.wrapped(e.getMessage())));
        }
        return topics;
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
    private void pickModel(Player player, Values values, Service service) {
        List<ActionButton> buttons = new ArrayList<>();
        for (String model : choices(values.model, service)) {
            boolean chosen = model.equals(values.model);
            buttons.add(button(Component.text().append(Component.text(chosen ? "✔ " : "", Chat.GO))
                            .append(Chat.model(model, chosen ? Chat.GO : NamedTextColor.WHITE)).build(),
                    chosen ? "Already selected" : service.about, player, values,
                    now -> show(player, values.withModel(model), List.of())));
        }
        List<Component> body = new ArrayList<>(List.of(Component.text().append(service.title)
                .append(Component.text("  Page " + (service.ordinal() + 1) + " of " + Service.values().length, NamedTextColor.GRAY)).build()));
        if (buttons.isEmpty()) {
            body.add(Chat.text(service.whenEmpty, NamedTextColor.GRAY));
        }
        for (int step : new int[]{-1, 1}) {
            int page = service.ordinal() + step;
            if (page >= 0 && page < Service.values().length) {
                Service other = Service.values()[page];
                buttons.add(button(Component.text().append(Component.text(step < 0 ? "← " : "", Chat.INFO)).append(other.title)
                        .append(Component.text(step < 0 ? "" : " →", Chat.INFO)).build(), other.about, player, values, now -> pickModel(player, values, other)));
            }
        }
        ActionButton back = button(Component.text("Back", NamedTextColor.GRAY), "Keep " + values.model, player, values, now -> show(player, values, List.of()));
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("Pick A Model", Chat.AI)).body(List.of(message(body))).build())
                .type(DialogType.multiAction(buttons).columns(1).exitAction(back).build())));
    }

    /** Between the pages and what is on them. */
    private static void line(ChestWindow window) {
        ItemStack line = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        line.editMeta(meta -> meta.setHideTooltip(true));
        for (int i = 0; i < ROW; i++) {
            window.put(ROW + i, line, null);
        }
    }

    /** Pages at the top, the open one in the middle, save and close at the bottom. */
    private void fill(Player player, ChestWindow window, Values values, Status status, List<Component> notes) {
        Consumer<Values> change = now -> fill(player, window, now, status, notes);
        window.clear();
        for (Page page : Page.values()) {
            boolean open = page == values.page;
            ItemStack tab = item(page.icon, Component.text(page.title, open ? Chat.GO : NamedTextColor.WHITE), page.about, List.of(),
                    open ? Component.text("✔ Open Now", Chat.GO) : ChestWindow.hint("Left Click", "Open"));
            tab.editMeta(meta -> meta.setEnchantmentGlintOverride(open));
            put(player, window, 1 + 2 * page.ordinal(), tab, open ? null : click -> change.accept(values.withPage(page)));
        }
        line(window);
        switch (values.page) {
            case BUILDING -> fillBuilding(player, window, values, change);
            case DISPLAY -> {
                put(player, window, 30, item(values.debug ? Material.LIME_DYE : Material.GRAY_DYE, Component.text("Debug", Chat.CHANGE),
                                "Shows build progress in your chat", List.of(value(onOff(values.debug))),
                                ChestWindow.hint("Left Click", values.debug ? "Turn Off" : "Turn On")),
                        click -> change.accept(values.withDebug(!values.debug)));
                put(player, window, 32, item(Material.PAINTING, Component.text("Settings Screen", Chat.CHANGE), "The window lets you type numbers",
                                List.of(option("Chest", values.chest), option("Window", !values.chest)), ChestWindow.hint("Left Click", "Switch")),
                        click -> change.accept(values.withChest(!values.chest)));
            }
            case CONNECTIONS -> fillConnections(player, window, values, status, notes);
            case ABOUT -> {
                int[] slots = {28, 29, 30, 32, 33, 34};
                for (int i = 0; i < status.about.size(); i++) {
                    Topic topic = status.about.get(i);
                    window.put(slots[i], item(topic.icon, Component.text(topic.title, Chat.INFO), topic.about, topic.facts), null);
                }
            }
        }
        put(player, window, 48, item(Material.EMERALD, Component.text("Save", Chat.GO), "Applies to the next build", List.of(),
                ChestWindow.hint("Left Click", "Save And Close")), click -> {
            player.closeInventory();
            save(player, values);
        });
        put(player, window, 50, item(Material.BARRIER, Component.text("Close", Chat.STOP), "Changes nothing", List.of(),
                ChestWindow.hint("Left Click", "Close Without Saving")), click -> player.closeInventory());
    }

    private void fillBuilding(Player player, ChestWindow window, Values values, Consumer<Values> change) {
        put(player, window, 28, item(Material.NETHER_STAR, Component.text("Model", Chat.AI), "The AI that designs your builds",
                List.of(value(Chat.model(values.model, Chat.GO))),
                ChestWindow.hint("Left Click", "Pick Another")), click -> pickModelInChest(player, values));
        put(player, window, 30, item(Material.SCAFFOLDING, Component.text("Largest Build", Chat.CHANGE), "Blocks along each side",
                        List.of(value(Component.text(values.maxSize, Chat.GO))),
                        ChestWindow.hint("Left Click", "+8"), ChestWindow.hint("Right Click", "-8"), ChestWindow.hint("Hold Shift", "1 At A Time")),
                click -> change.accept(values.withMaxSize(values.maxSize + step(click, 8, 1))));
        put(player, window, 32, item(Material.BRICKS, Component.text("Most Blocks", Chat.CHANGE), "Blocks in one whole build",
                        List.of(value(Component.text(String.format(Locale.US, "%,d", number(values.maxBlocks)), Chat.GO))),
                        ChestWindow.hint("Left Click", "+10,000"), ChestWindow.hint("Right Click", "-10,000"), ChestWindow.hint("Hold Shift", "1,000 At A Time")),
                click -> change.accept(values.withMaxBlocks(number(values.maxBlocks) + step(click, 10_000, 1_000))));
        put(player, window, 34, item(Material.STRUCTURE_VOID, Component.text("Outline", Chat.CHANGE), "Shows where a build will go before placing it",
                        List.of(value(onOff(values.outline))), ChestWindow.hint("Left Click", values.outline ? "Turn Off" : "Turn On")),
                click -> change.accept(values.withOutline(!values.outline)));
    }

    private void fillConnections(Player player, ChestWindow window, Values values, Status status, List<Component> notes) {
        window.put(29, item(Material.AMETHYST_SHARD, Chat.provider(false), "Uses the key in plugins/Builder/keys.yml",
                connection(false, status.geminiProblem, KEY_ADDED)), null);
        put(player, window, 31, item(Material.ENDER_EYE, Component.text("Test Connections", Chat.INFO), "Checks both, without using tokens", notes,
                        ChestWindow.hint("Left Click", "Test")),
                click -> {
                    // Changes made while it runs would be lost when the results open it again.
                    player.closeInventory();
                    test(player, values);
                });
        boolean signedIn = status.chatGptProblem == null;
        put(player, window, 33, item(Material.ENDER_PEARL, Chat.provider(true), "Uses your own ChatGPT plan",
                        connection(true, status.chatGptProblem, SIGNED_IN),
                        ChestWindow.hint("Left Click", (signedIn ? "Sign Out" : "Sign In") + " (Closes Without Saving)")),
                click -> {
                    player.closeInventory();
                    (signedIn ? signOut : signIn).accept(player);
                });
    }

    private void pickModelInChest(Player player, Values values) {
        ChestWindow window = new ChestWindow(6 * ROW, Component.text("Pick A Model"), null);
        fillModels(player, window, values, Service.of(values.model));
        window.open(player);
    }

    private void fillModels(Player player, ChestWindow window, Values values, Service service) {
        window.clear();
        for (Service page : Service.values()) {
            boolean open = page == service;
            ItemStack tab = item(page.icon, page.title, page.about, List.of(),
                    open ? Component.text("✔ Open Now", Chat.GO) : ChestWindow.hint("Left Click", "Open"));
            tab.editMeta(meta -> meta.setEnchantmentGlintOverride(open));
            put(player, window, 2 + 2 * page.ordinal(), tab, open ? null : click -> fillModels(player, window, values, page));
        }
        line(window);
        // shortcut: shows the first 27 models of a service. Add pages within it if one ever lists more.
        List<String> choices = choices(values.model, service).stream().limit(3 * ROW).toList();
        for (int i = 0; i < choices.size(); i++) {
            String model = choices.get(i);
            boolean chosen = model.equals(values.model);
            ItemStack item = item(service.icon, Chat.model(model, chosen ? Chat.GO : NamedTextColor.WHITE), service.about, List.of(),
                    chosen ? Component.text("✔ Already Selected", Chat.GO) : ChestWindow.hint("Left Click", "Select"));
            item.editMeta(meta -> meta.setEnchantmentGlintOverride(chosen));
            put(player, window, 2 * ROW + i, item, chosen ? null : click -> show(player, values.withModel(model), List.of()));
        }
        if (choices.isEmpty()) {
            window.put(31, item(Material.LIGHT_GRAY_DYE, Component.text("No Models Yet", NamedTextColor.WHITE), service.whenEmpty, List.of()), null);
        }
        put(player, window, 5 * ROW + 4, item(Material.ARROW, Component.text("Back"), "Keeps the model you had", List.of(),
                ChestWindow.hint("Left Click", "Go Back")), click -> show(player, values, List.of()));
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
    private List<String> choices(String current, Service service) {
        return choices(current).stream().filter(model -> Service.of(model) == service).toList();
    }

    private List<String> choices(String current) {
        return Stream.concat(models.all().stream(), Stream.of(current)).distinct().toList();
    }

    /** {@code click} gets what is filled in now. {@code shown} has what this page can't send back, such as the model. */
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
        return new Values(shown.page, shown.model, size == null ? shown.maxSize : Math.round(size), blocks == null ? shown.maxBlocks : blocks,
                checked(answer, "outline", shown.outline), checked(answer, "debug", shown.debug), checked(answer, "chest", shown.chest));
    }

    private static boolean checked(DialogResponseView answer, String name, boolean shown) {
        // Null if that box is on another page.
        Boolean checked = answer.getBoolean(name);
        return checked == null ? shown : checked;
    }

    private void save(Player player, Values values) {
        long maxBlocks = number(values.maxBlocks);
        if (values.maxSize < 1 || values.maxSize > BuildCommand.LARGEST || !choices(models.current()).contains(values.model)) {
            Chat.error(player, "Those settings can't be used anymore. Open /builder settings again.");
            return;
        }
        if (maxBlocks < 1) {
            show(player, values.withPage(Page.BUILDING), List.of(Component.text("Nothing is saved yet: most blocks has to be a whole number from 1 up.", Chat.STOP)));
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
