package dev.stevanoac.builder.chat;

import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.Service;
import dev.stevanoac.builder.design.Blueprint;
import dev.stevanoac.builder.design.SavedObject;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.net.URI;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** All chat output. Dynamic text only ever goes into Component.text, so it is never parsed as markup. */
public final class Chat {

    // Every colour has one meaning, in chat and in windows.
    /** Tells something, or only shows something. */
    public static final TextColor INFO = TextColor.color(0x5EB1FF);
    /** Goes on, keeps something, or went well. */
    public static final TextColor GO = TextColor.color(0x5FE08A);
    /** Stops or removes something, or went wrong. */
    public static final TextColor STOP = TextColor.color(0xFF6B6B);
    /** Changes a build or a setting. */
    public static final TextColor CHANGE = TextColor.color(0xFFC857);
    /** Asks the AI. */
    public static final TextColor AI = TextColor.color(0xC792FF);

    // The services keep the colours of their own logos.
    private static final Map<Service, Component> SERVICES = new EnumMap<>(Map.of(
            Service.GEMINI, MiniMessage.miniMessage().deserialize("<gradient:#4285F4:#EA4335:#FBBC04:#34A853>Gemini</gradient>"),
            Service.ANTHROPIC, Component.text("Anthropic", TextColor.color(0xD97757)),
            Service.CHATGPT, Component.text("ChatGPT", TextColor.color(0x10A37F)),
            // These two logos are black and white.
            Service.OPENAI, Component.text("OpenAI", TextColor.color(0xFFFFFF)),
            Service.OPENCODE, Component.text("OpenCode", TextColor.color(0xCFCECD))));
    /** The order of commands in the help, so the same colours stand together. */
    private static final List<TextColor> ORDER = List.of(AI, GO, CHANGE, INFO, STOP);

    private Chat() {
    }

    public static Component service(Service service) {
        return SERVICES.get(service).decorate(TextDecoration.BOLD);
    }

    /** The model with its service in front. */
    public static Component model(String model, TextColor colour) {
        return Component.text().append(service(Service.of(model))).append(Component.text(" " + Service.id(model), colour)).build();
    }

    /** Text in which the services have their own colours. */
    public static Component text(String text, TextColor colour) {
        Component result = Component.text(text, colour);
        for (Map.Entry<Service, Component> service : SERVICES.entrySet()) {
            result = result.replaceText(replace -> replace.matchLiteral(service.getKey().title).replacement(service.getValue()));
        }
        return result;
    }

    public static void info(Audience to, String message) {
        line(to, "● ", INFO, message, NamedTextColor.WHITE);
    }

    public static void success(Audience to, String message) {
        line(to, "✔ ", GO, message, NamedTextColor.WHITE);
    }

    public static void error(Audience to, String message) {
        line(to, "✖ ", STOP, message, NamedTextColor.WHITE);
    }

    public static void debug(Audience to, String message) {
        line(to, "· ", NamedTextColor.DARK_GRAY, message, NamedTextColor.GRAY);
    }

    /** The line above the hotbar while a build is designed. {@code bright} alternates, so it looks alive. */
    public static void progress(Audience to, Progress.Step step, String detail, String model, long seconds, boolean bright) {
        TextColor colour = switch (step) {
            case PREPARING, WAITING -> INFO;
            case THINKING, WRITING -> AI;
            case RETRYING -> CHANGE;
            case CHECKING -> GO;
        };
        var line = Component.text()
                .append(Component.text("● ", bright ? colour : NamedTextColor.DARK_GRAY))
                .append(Component.text(step.label, colour));
        if (!detail.isEmpty()) {
            // Longer lines run off small screens.
            line.append(Component.text(": " + (detail.length() > 40 ? detail.substring(0, 39).strip() + "…" : detail), NamedTextColor.WHITE));
        }
        to.sendActionBar(line.append(Component.text(" | ", NamedTextColor.DARK_GRAY))
                .append(Component.text(model, NamedTextColor.GRAY))
                .append(Component.text(" | ", NamedTextColor.DARK_GRAY))
                .append(Component.text("%d:%02d".formatted(seconds / 60, seconds % 60), CHANGE)));
    }

    /** The messages at the start of a design, to be sent one by one. {@code style} is a reference folder, or null. */
    public static List<Component> designing(String before, String model, String prompt, String style) {
        var asked = Component.text().append(Component.text("Prompt: ", AI)).append(Component.text(prompt, NamedTextColor.WHITE));
        if (style != null) {
            asked.appendNewline().append(Component.text("Style: ", AI)).append(Component.text(style, NamedTextColor.WHITE));
        }
        return List.of(
                Component.text().appendNewline()
                        .append(Component.text("● ", AI))
                        .append(Component.text(before, NamedTextColor.WHITE))
                        .append(model(model, AI)).build(),
                asked.build(),
                Component.text("This can take a few minutes.", NamedTextColor.GRAY, TextDecoration.ITALIC),
                button("Cancel", STOP, ClickEvent.runCommand("/build cancel"), "Stop designing this"));
    }

    /** A design that waits for a place. */
    public static void outline(Audience to, String message, String size) {
        to.sendMessage(Component.empty());
        to.sendMessage(Component.text()
                .append(Component.text("● ", INFO))
                .append(Component.text(message, NamedTextColor.WHITE))
                .appendNewline()
                .append(Component.text("Size: ", INFO)).append(Component.text(size, NamedTextColor.WHITE))
                .appendNewline()
                .append(button("Place", GO, ClickEvent.runCommand("/build --place"), "Build it where the box is"))
                .append(Component.space())
                .append(button("Move here", CHANGE, ClickEvent.runCommand("/build --move"), "Moves the box in front of you"))
                .append(Component.space())
                .append(button("Discard", STOP, ClickEvent.runCommand("/build --discard"), "Throws this design away")));
    }

    public static void undone(Audience to, String message) {
        success(to, message);
        to.sendMessage(button("Redo", GO, ClickEvent.runCommand("/build redo"), "Bring it back. Doesn't use the AI."));
    }

    public static void redone(Audience to, String name) {
        success(to, "\"" + name + "\" is back.");
        to.sendMessage(button("Undo", STOP, ClickEvent.runCommand("/build undo"), "Remove your last build"));
    }

    /** Ways to go on with a build that is over the limit. {@code raise} is 0 if raising the limit isn't possible. */
    public static void offerSize(Audience to, int limit, int raise) {
        var line = Component.text().append(button("Build it at " + limit, GO, ClickEvent.runCommand("/build --fit"),
                "The AI scales it down to fit"));
        if (raise > 0) {
            line.append(Component.space()).append(button("Raise the limit to " + raise, CHANGE, ClickEvent.runCommand("/build --raise"),
                    "Changes the largest build for everyone, then designs this one.\n"
                            + "Big builds can also reach the most blocks allowed. Both are in /builder settings."));
        }
        to.sendMessage(line);
    }

    public static void built(Audience to, String name, boolean maySave) {
        to.sendMessage(Component.empty());
        var line = Component.text()
                .append(Component.text("✔ ", GO))
                .append(Component.text("Built \"", NamedTextColor.WHITE))
                .append(Component.text(name, GO))
                .append(Component.text("\"", NamedTextColor.WHITE))
                .appendNewline()
                .append(button("Undo", STOP, ClickEvent.runCommand("/build undo"), "Remove your last build"))
                .append(Component.space())
                .append(button("Improve", AI, ClickEvent.runCommand("/build improve"), "The AI looks at the build and fixes mistakes.\n"
                        + "To ask for something, type /build improve <what to change>"));
        if (maySave) {
            line.append(Component.space()).append(button("Save", GO, ClickEvent.suggestCommand("/build save "),
                    "Keep it as an object for later builds"));
        }
        to.sendMessage(line);
    }

    /** Which blocks couldn't be used. {@code all} also lists them, for players who haven't seen that yet. */
    public static void replaced(Audience to, List<Blueprint.Replacement> replacements, boolean all) {
        if (all) {
            info(to, "Some blocks don't exist or aren't allowed, so I used others:");
            for (Blueprint.Replacement one : replacements.subList(0, Math.min(10, replacements.size()))) {
                to.sendMessage(Component.text()
                        .append(Component.text("- ", NamedTextColor.DARK_GRAY))
                        .append(Component.text(one.wanted(), STOP))
                        .append(Component.text(" → ", NamedTextColor.DARK_GRAY))
                        .append(Component.text(one.used(), GO)));
            }
            if (replacements.size() > 10) {
                to.sendMessage(Component.text("and " + (replacements.size() - 10) + " more", NamedTextColor.GRAY));
            }
        }
        to.sendMessage(button("Change blocks", CHANGE, ClickEvent.runCommand("/build --blocks"),
                "Pick other blocks yourself. Doesn't use the AI."));
    }

    public static void saved(Audience to, String name) {
        success(to, "Saved as \"" + name + "\". You can now ask for it in builds.");
        to.sendMessage(button("Describe it", AI, ClickEvent.suggestCommand("/builder describe"),
                "Lets the AI describe new objects, so it knows when to use them"));
    }

    /** One section a page. {@code root} is the command it was asked with, and the pages with admin commands are only for admins. */
    public static void help(Audience to, String root, int page, boolean admin, String currentModel) {
        List<CommandInfo.Section> pages = Arrays.stream(CommandInfo.Section.values())
                .filter(section -> admin || section != CommandInfo.Section.SETUP).toList();
        int shown = Math.clamp(page, 1, pages.size());
        CommandInfo.Section section = pages.get(shown - 1);
        to.sendMessage(Component.empty());
        to.sendMessage(Component.text()
                .append(Component.text("Builder", INFO, TextDecoration.BOLD))
                .append(Component.text(" » ", NamedTextColor.DARK_GRAY))
                .append(model(currentModel, AI)));
        heading(to, section.title, section.colour);
        CommandInfo.ALL.stream().filter(one -> one.section() == section)
                .sorted(Comparator.comparingInt(one -> ORDER.indexOf(one.colour()))).forEach(one -> command(to, one));
        to.sendMessage(Component.empty());
        if (shown == 1) {
            String example = "/build a small stone watchtower";
            to.sendMessage(Component.text()
                    .append(Component.text("Try ", NamedTextColor.GRAY))
                    .append(Component.text(example, AI)
                            .clickEvent(ClickEvent.suggestCommand(example))
                            .hoverEvent(Component.text("Click to put this in your chat box"))));
            to.sendMessage(Component.empty());
        }
        to.sendMessage(Component.text()
                .append(turn("← Back", root, shown - 1, pages))
                .append(Component.text("  Page " + shown + " of " + pages.size() + "  ", NamedTextColor.GRAY))
                .append(turn("Next →", root, shown + 1, pages)));
    }

    private static Component turn(String label, String root, int page, List<CommandInfo.Section> pages) {
        return page < 1 || page > pages.size() ? Component.text("[" + label + "]", NamedTextColor.DARK_GRAY)
                : button(label, INFO, ClickEvent.runCommand("/" + root + " help " + page), "Page " + page + ": " + pages.get(page - 1).title);
    }

    public static void models(Audience to, List<String> models, String current) {
        to.sendMessage(Component.empty());
        to.sendMessage(Component.text("Models", INFO, TextDecoration.BOLD));
        if (models.isEmpty()) {
            to.sendMessage(Component.text("None listed. Add them under 'models' in config.yml.", NamedTextColor.GRAY));
        }
        for (String model : models) {
            boolean active = model.equalsIgnoreCase(current);
            to.sendMessage(Component.text()
                    .append(Component.text(active ? "● " : "○ ", active ? GO : NamedTextColor.DARK_GRAY))
                    .append(model(model, active ? GO : NamedTextColor.WHITE))
                    .append(Component.text(active ? " (selected)" : "", NamedTextColor.GRAY))
                    .clickEvent(ClickEvent.runCommand("/builder model " + model))
                    .hoverEvent(Component.text(active ? "Already selected" : "Click to select")));
        }
        to.sendMessage(Component.empty());
    }

    public static void objects(Audience to, Map<String, SavedObject> objects) {
        to.sendMessage(Component.empty());
        to.sendMessage(Component.text("Objects", INFO, TextDecoration.BOLD));
        if (objects.isEmpty()) {
            to.sendMessage(Component.text("None yet. Put .schem or .schematic files in plugins/Builder/objects.", NamedTextColor.GRAY));
        }
        objects.forEach((name, object) -> to.sendMessage(Component.text()
                .append(Component.text(name, INFO))
                .append(Component.text(" » ", NamedTextColor.DARK_GRAY))
                .append(Component.text(object.description().isEmpty() ? object.summary() : object.description(), NamedTextColor.GRAY))
                .clickEvent(ClickEvent.suggestCommand("/build a small scene with my " + name))
                .hoverEvent(Component.text(object.summary() + "\nClick to use it in a build"))));
        to.sendMessage(Component.empty());
    }

    /** Buttons that send the same request to a different model, without changing the default one. */
    public static void offerModels(Audience to, List<String> models) {
        if (models.isEmpty()) {
            return;
        }
        to.sendMessage(Component.text("Try the same build with:", NamedTextColor.GRAY));
        for (String model : models) {
            to.sendMessage(button(model(model, AI), AI, ClickEvent.runCommand("/build retry " + model), "Build it with this model"));
        }
    }

    public static void login(Audience to, URI url) {
        to.sendMessage(Component.text()
                .append(Component.text("● ", INFO))
                .append(button("Continue with ChatGPT", GO, ClickEvent.openUrl(url.toString()), "Opens OpenAI's sign-in page in your browser")));
        to.sendMessage(Component.text("Open it on the PC that runs this server, within 5 minutes.", NamedTextColor.GRAY));
    }

    /** Where to see what's left, because no provider tells the plugin. */
    public static void usagePage(Audience to, Service service) {
        to.sendMessage(button(service == Service.GEMINI ? "Gemini limits" : "Manage usage", INFO, ClickEvent.openUrl(service.usagePage),
                "Opens your " + service.title + " usage page"));
    }

    private static void line(Audience to, String symbol, TextColor symbolColor, String message, TextColor color) {
        to.sendMessage(Component.text()
                .append(Component.text(symbol, symbolColor))
                .append(text(message, color)));
    }

    private static void heading(Audience to, String text, TextColor colour) {
        to.sendMessage(Component.empty());
        to.sendMessage(Component.text(text, colour, TextDecoration.BOLD));
    }

    private static Component button(String label, TextColor colour, ClickEvent<?> click, String hover) {
        return button(text(label, colour), colour, click, hover);
    }

    private static Component button(Component label, TextColor colour, ClickEvent<?> click, String hover) {
        return Component.text().color(colour).append(Component.text("[")).append(label).append(Component.text("]"))
                .clickEvent(click).hoverEvent(text(hover, colour)).build();
    }

    private static void command(Audience to, CommandInfo command) {
        boolean runs = command.fixed().equals(command.syntax());
        to.sendMessage(Component.text()
                .append(command.name())
                .append(Component.text(" » ", NamedTextColor.DARK_GRAY))
                .append(text(command.summary(), NamedTextColor.GRAY))
                .clickEvent(runs ? ClickEvent.runCommand(command.syntax()) : ClickEvent.suggestCommand(command.fixed() + " "))
                .hoverEvent(Component.text().append(text(command.details(), NamedTextColor.WHITE)).appendNewline()
                        .append(text(command.button() == null ? "" : "Chat button: [" + command.button() + "]\n", NamedTextColor.GRAY))
                        .append(Component.text(runs ? "Click to run" : "Click to type it", command.colour())).build()));
    }
}
