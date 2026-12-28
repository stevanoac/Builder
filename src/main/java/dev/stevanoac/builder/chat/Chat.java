package dev.stevanoac.builder.chat;

import dev.stevanoac.builder.design.Blueprint;
import dev.stevanoac.builder.design.SavedObject;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.net.URI;
import java.util.List;
import java.util.Map;

/** All chat output. Dynamic text only ever goes into Component.text, so it is never parsed as markup. */
public final class Chat {

    private static final TextColor ACCENT = TextColor.color(0x5EB1FF);

    private Chat() {
    }

    public static void info(Audience to, String message) {
        line(to, "● ", ACCENT, message, NamedTextColor.WHITE);
    }

    public static void success(Audience to, String message) {
        line(to, "✔ ", NamedTextColor.GREEN, message, NamedTextColor.WHITE);
    }

    public static void error(Audience to, String message) {
        line(to, "✖ ", NamedTextColor.RED, message, NamedTextColor.WHITE);
    }

    public static void debug(Audience to, String message) {
        line(to, "· ", NamedTextColor.DARK_GRAY, message, NamedTextColor.GRAY);
    }

    public static void designing(Audience to, String message) {
        to.sendMessage(Component.text()
                .append(Component.text("● ", ACCENT))
                .append(Component.text(message + "  ", NamedTextColor.WHITE))
                .append(Component.text("[Cancel]", ACCENT)
                        .clickEvent(ClickEvent.runCommand("/build cancel"))
                        .hoverEvent(Component.text("Stop designing this"))));
    }

    /** Ways to go on with a build that is over the limit. {@code raise} is 0 if raising the limit isn't possible. */
    public static void offerSize(Audience to, int limit, int raise) {
        var line = Component.text()
                .append(Component.text("[Build it at " + limit + "]", ACCENT)
                        .clickEvent(ClickEvent.runCommand("/build --fit"))
                        .hoverEvent(Component.text("The AI scales it down to fit")));
        if (raise > 0) {
            line.append(Component.text("  "))
                    .append(Component.text("[Raise the limit to " + raise + "]", ACCENT)
                            .clickEvent(ClickEvent.runCommand("/build --raise"))
                            .hoverEvent(Component.text("Changes max-size for every build, then designs this one.\n"
                                    + "Big builds can also reach max-blocks. Both are in config.yml.")));
        }
        to.sendMessage(line);
    }

    public static void built(Audience to, String name, boolean maySave) {
        var line = Component.text()
                .append(Component.text("✔ ", NamedTextColor.GREEN))
                .append(Component.text("Built \"" + name + "\"  ", NamedTextColor.WHITE))
                .append(Component.text("[Undo]", ACCENT)
                        .clickEvent(ClickEvent.runCommand("/build undo"))
                        .hoverEvent(Component.text("Remove your last build")))
                .append(Component.text("  "))
                .append(Component.text("[Improve]", ACCENT)
                        .clickEvent(ClickEvent.runCommand("/build improve"))
                        .hoverEvent(Component.text("The AI looks at the build and fixes mistakes.\n"
                                + "To ask for something, type /build improve <what to change>")));
        if (maySave) {
            line.append(Component.text("  "))
                    .append(Component.text("[Save]", ACCENT)
                            .clickEvent(ClickEvent.suggestCommand("/build save "))
                            .hoverEvent(Component.text("Keep it as an object for later builds")));
        }
        to.sendMessage(line);
    }

    /** Which blocks couldn't be used. {@code all} also lists them, for players who haven't seen that yet. */
    public static void replaced(Audience to, List<Blueprint.Replacement> replacements, boolean all) {
        if (all) {
            info(to, "Some blocks don't exist or aren't allowed, so I used others:");
            for (Blueprint.Replacement one : replacements.subList(0, Math.min(10, replacements.size()))) {
                to.sendMessage(Component.text()
                        .append(Component.text("  " + one.wanted() + " → ", NamedTextColor.GRAY))
                        .append(Component.text(one.used(), NamedTextColor.WHITE)));
            }
            if (replacements.size() > 10) {
                to.sendMessage(Component.text("  and " + (replacements.size() - 10) + " more", NamedTextColor.GRAY));
            }
        }
        to.sendMessage(Component.text("[Change blocks]", ACCENT)
                .clickEvent(ClickEvent.runCommand("/build --blocks"))
                .hoverEvent(Component.text("Pick other blocks yourself. Doesn't use the AI.")));
    }

    public static void saved(Audience to, String name) {
        success(to, "Saved as \"" + name + "\". You can now ask for it in builds.");
        to.sendMessage(Component.text("[Describe it]", ACCENT)
                .clickEvent(ClickEvent.suggestCommand("/builder describe"))
                .hoverEvent(Component.text("Lets the AI describe new objects, so it knows when to use them")));
    }

    public static void help(Audience to, String currentModel) {
        to.sendMessage(Component.empty());
        to.sendMessage(Component.text()
                .append(Component.text("Builder", ACCENT, TextDecoration.BOLD))
                .append(Component.text("  " + currentModel, NamedTextColor.GRAY)));
        command(to, "/build <description>", "Design and place a build", ClickEvent.suggestCommand("/build "));
        command(to, "/build --ref <folder> <description>", "Follow the style of your references", ClickEvent.suggestCommand("/build --ref "));
        command(to, "/build improve <what to change>", "Fix or change your last build", ClickEvent.suggestCommand("/build improve "));
        command(to, "/build --blocks", "Change blocks the AI got wrong", ClickEvent.runCommand("/build --blocks"));
        command(to, "/build cancel", "Stop the design being made", ClickEvent.runCommand("/build cancel"));
        command(to, "/build undo", "Remove your last build", ClickEvent.runCommand("/build undo"));
        command(to, "/build save <name>", "Keep your last build as an object", ClickEvent.suggestCommand("/build save "));
        command(to, "/builder settings", "Connections, model and limits", ClickEvent.runCommand("/builder settings"));
        command(to, "/builder model <name>", "Switch model", ClickEvent.suggestCommand("/builder model "));
        command(to, "/builder models", "List models", ClickEvent.runCommand("/builder models"));
        command(to, "/builder objects", "List your own objects", ClickEvent.runCommand("/builder objects"));
        command(to, "/builder describe", "Let the AI describe your objects", ClickEvent.runCommand("/builder describe"));
        command(to, "/builder login", "Use your ChatGPT plan", ClickEvent.runCommand("/builder login"));
        command(to, "/builder debug", "Toggle build progress messages", ClickEvent.runCommand("/builder debug"));
        String example = "/build a small stone watchtower";
        to.sendMessage(Component.text()
                .append(Component.text("Try ", NamedTextColor.GRAY))
                .append(Component.text(example, ACCENT)
                        .clickEvent(ClickEvent.suggestCommand(example))
                        .hoverEvent(Component.text("Click to put this in your chat box"))));
        to.sendMessage(Component.empty());
    }

    public static void models(Audience to, List<String> models, String current) {
        to.sendMessage(Component.empty());
        to.sendMessage(Component.text("Models", ACCENT, TextDecoration.BOLD));
        if (models.isEmpty()) {
            to.sendMessage(Component.text("None listed. Add them under 'models' in config.yml.", NamedTextColor.GRAY));
        }
        for (String model : models) {
            boolean active = model.equalsIgnoreCase(current);
            to.sendMessage(Component.text()
                    .append(Component.text(active ? "● " : "○ ", active ? ACCENT : NamedTextColor.DARK_GRAY))
                    .append(Component.text(model, active ? NamedTextColor.WHITE : NamedTextColor.GRAY))
                    .append(Component.text(active ? "  current" : "", NamedTextColor.DARK_GRAY))
                    .clickEvent(ClickEvent.runCommand("/builder model " + model))
                    .hoverEvent(Component.text("Use this model")));
        }
        to.sendMessage(Component.empty());
    }

    public static void objects(Audience to, Map<String, SavedObject> objects) {
        to.sendMessage(Component.empty());
        to.sendMessage(Component.text("Objects", ACCENT, TextDecoration.BOLD));
        if (objects.isEmpty()) {
            to.sendMessage(Component.text("None yet. Put .schem or .schematic files in plugins/Builder/objects.", NamedTextColor.GRAY));
        }
        objects.forEach((name, object) -> to.sendMessage(Component.text()
                .append(Component.text(name, NamedTextColor.WHITE))
                .append(Component.text("  " + (object.description().isEmpty() ? object.summary() : object.description()), NamedTextColor.GRAY))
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
            to.sendMessage(Component.text("[" + model + "]", ACCENT)
                    .clickEvent(ClickEvent.runCommand("/build retry " + model))
                    .hoverEvent(Component.text("Build it with this model")));
        }
    }

    public static void login(Audience to, URI url) {
        to.sendMessage(Component.text()
                .append(Component.text("● ", ACCENT))
                .append(Component.text("[Continue with ChatGPT]", ACCENT)
                        .clickEvent(ClickEvent.openUrl(url.toString()))
                        .hoverEvent(Component.text("Opens OpenAI's sign-in page in your browser"))));
        to.sendMessage(Component.text("Open it on the PC that runs this server, within 5 minutes.", NamedTextColor.GRAY));
    }

    /** Where to see what's left, because no provider tells the plugin. */
    public static void usagePage(Audience to, boolean chatGpt) {
        if (chatGpt) {
            manageUsage(to);
            return;
        }
        to.sendMessage(Component.text("[Gemini limits]", ACCENT)
                .clickEvent(ClickEvent.openUrl("https://aistudio.google.com/rate-limit"))
                .hoverEvent(Component.text("Opens your Gemini usage page")));
    }

    public static void manageUsage(Audience to) {
        to.sendMessage(Component.text("[Manage usage]", ACCENT)
                .clickEvent(ClickEvent.openUrl("https://chatgpt.com/settings/usage"))
                .hoverEvent(Component.text("Opens your ChatGPT usage page")));
    }

    private static void line(Audience to, String symbol, TextColor symbolColor, String message, TextColor color) {
        to.sendMessage(Component.text()
                .append(Component.text(symbol, symbolColor))
                .append(Component.text(message, color)));
    }

    private static void command(Audience to, String syntax, String description, ClickEvent click) {
        to.sendMessage(Component.text()
                .append(Component.text(syntax, ACCENT))
                .append(Component.text("  " + description, NamedTextColor.GRAY))
                .clickEvent(click)
                .hoverEvent(Component.text(click.action() == ClickEvent.Action.RUN_COMMAND
                        ? "Click to run" : "Click to type it")));
    }
}
