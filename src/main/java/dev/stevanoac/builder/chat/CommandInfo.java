package dev.stevanoac.builder.chat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

import java.util.List;

/**
 * What a command does, for the help. Each section is one page. {@code button} is the chat button that runs it, or null.
 */
public record CommandInfo(Section section, String syntax, TextColor colour, String summary, String details, String button) {

    public enum Section {
        DESIGNING("Designing", Chat.AI), PLACING("Placing", Chat.GO), BUILDS("Your Builds", Chat.CHANGE), SETUP("Setup", Chat.INFO);

        public final String title;
        public final TextColor colour;

        Section(String title, TextColor colour) {
            this.title = title;
            this.colour = colour;
        }
    }

    public static final List<CommandInfo> ALL = List.of(
            typed(Section.DESIGNING, "/build <description>", Chat.AI, "Design a build",
                    "The AI designs what you describe. You can add a size, such as 30 wide."),
            typed(Section.DESIGNING, "/build --ref <folder> <description>", Chat.AI, "Copy a style",
                    "Like /build, but the AI first looks at the pictures and schematics in one of your folders in plugins/Builder/references."),
            typed(Section.DESIGNING, "/build improve <what to change>", Chat.AI, "Fix or change your last build",
                    "The AI looks at pictures of your last build and makes a better version in the same spot. Leave out the change to let it find mistakes itself."),
            new CommandInfo(Section.DESIGNING, "/build cancel", Chat.STOP, "Stop the design being made",
                    "Stops the AI while it is still designing. Nothing is placed.", "Cancel"),
            clicked(Section.DESIGNING, "/build retry <model>", Chat.AI, "Try again with another model",
                    "Sends your last request again to the model you pick. Offered when a model is busy or over its limit.", "a model's name"),
            clicked(Section.DESIGNING, "/build --fit", Chat.GO, "Make a build that is too big fit",
                    "For when you ask for more than the size limit. The AI scales the build down to the limit.", "Build it at 64"),
            clicked(Section.DESIGNING, "/build --raise", Chat.CHANGE, "Allow a build that is too big",
                    "For when you ask for more than the size limit. Raises the limit for everyone, then designs the build. Admins only.", "Raise the limit to 100"),
            clicked(Section.PLACING, "/build --place", Chat.GO, "Build the finished design",
                    "Places the design exactly where the particle box is.", "Place"),
            clicked(Section.PLACING, "/build --move", Chat.CHANGE, "Move the box in front of you",
                    "Walk to a better spot, look where the build should go, then use this. Nothing is placed yet.", "Move here"),
            clicked(Section.PLACING, "/build --discard", Chat.STOP, "Throw the finished design away",
                    "Removes the particle box and the design in it, without building anything. You can't get that design back.", "Discard"),
            typed(Section.BUILDS, "/build history", Chat.INFO, "Go to a build, or build it again",
                    "Shows your last 10 builds. Left click teleports you there, right click builds it again where you stand, without the AI."),
            new CommandInfo(Section.BUILDS, "/build --blocks", Chat.CHANGE, "Change blocks the AI got wrong",
                    "Sometimes the AI picks a block that doesn't exist or isn't allowed, and Builder uses another. Here you choose a different one, without the AI.",
                    "Change blocks"),
            typed(Section.BUILDS, "/build undo", Chat.STOP, "Remove your last build",
                    "Brings back what was there before. After an improvement, it brings back the version before it. Containers with items in them stay."),
            typed(Section.BUILDS, "/build redo", Chat.GO, "Bring back what you undid",
                    "Works until you build something else or the server restarts. Doesn't use the AI."),
            typed(Section.BUILDS, "/build save <name>", Chat.GO, "Keep your last build as an object",
                    "Saves it as a schematic, so you can ask for it by name in later builds. Admins only."),
            typed(Section.SETUP, "/builder settings", Chat.CHANGE, "Change the settings",
                    "Model, limits, outline, debug and connections, plus what the AI has used."),
            typed(Section.SETUP, "/builder model <name>", Chat.CHANGE, "Switch model", "The same as picking a model in the settings."),
            typed(Section.SETUP, "/builder models", Chat.INFO, "List models", "Shows every model in chat. Click one to use it."),
            typed(Section.SETUP, "/builder debug", Chat.CHANGE, "Turn debug on or off", "Debug shows each step of a build in your chat. It is also in the settings."),
            typed(Section.SETUP, "/builder objects", Chat.INFO, "List your own objects",
                    "Objects are schematics in plugins/Builder/objects that the AI can use inside builds."),
            typed(Section.SETUP, "/builder describe", Chat.AI, "Let the AI describe your objects",
                    "The AI looks at each new object once and writes down what it is, so it knows when to use it."),
            typed(Section.SETUP, "/builder login", Chat.GO, "Use your ChatGPT plan",
                    "Gives you a link to sign in with. Open it on the PC that runs the server."),
            typed(Section.SETUP, "/builder logout", Chat.STOP, "Sign out of ChatGPT", "Builds can't use your ChatGPT plan until you sign in again."));

    private static CommandInfo typed(Section section, String syntax, TextColor colour, String summary, String details) {
        return new CommandInfo(section, syntax, colour, summary, details, null);
    }

    private static CommandInfo clicked(Section section, String syntax, TextColor colour, String summary, String details, String button) {
        return new CommandInfo(section, syntax, colour, summary, details, button);
    }

    /** What is typed as it is, without what the player fills in. */
    public String fixed() {
        return syntax.replaceFirst(" <.*", "");
    }

    /** What the player fills in looks different from what they type as it is. */
    public Component name() {
        return Component.text().append(Component.text(fixed(), colour))
                .append(Component.text(syntax.substring(fixed().length()), NamedTextColor.WHITE)).build();
    }
}
