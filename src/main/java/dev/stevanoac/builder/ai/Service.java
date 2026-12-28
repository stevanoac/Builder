package dev.stevanoac.builder.ai;

/** Where a model runs and who pays for it, told from its name. */
public enum Service {
    GEMINI("Gemini", "https://aistudio.google.com/rate-limit"),
    ANTHROPIC("Anthropic", "https://platform.claude.com/usage"),
    CHATGPT("ChatGPT", "https://chatgpt.com/settings/usage"),
    OPENAI("OpenAI", "https://platform.openai.com/usage"),
    OPENCODE("OpenCode", "https://opencode.ai/console");

    public final String title;
    /** Where the owner sees what was used, and adds credit. */
    public final String usagePage;

    Service(String title, String usagePage) {
        this.title = title;
        this.usagePage = usagePage;
    }

    public static Service of(String model) {
        return model.startsWith(OPENAI.prefix()) ? OPENAI
                : model.startsWith(OPENCODE.prefix()) ? OPENCODE
                : model.startsWith("claude") ? ANTHROPIC
                : model.startsWith("gemini") ? GEMINI : CHATGPT;
    }

    /** The name the service itself uses. */
    public static String id(String model) {
        return model.substring(of(model).prefix().length());
    }

    /** Tells apart the services that offer the same models. */
    public String prefix() {
        return this == OPENAI ? "openai/" : this == OPENCODE ? "opencode/" : "";
    }

    /** Only Gemini has a free key. The others are for admins, because builds cost the owner money or part of a plan. */
    public boolean ownerPays() {
        return this != GEMINI;
    }
}
