package dev.stevanoac.builder.command;

import dev.stevanoac.commando.adapter.ArgumentAdapter;
import org.bukkit.command.CommandSender;

import java.util.List;
import java.util.function.Supplier;

/** A model from config.yml or the signed-in ChatGPT account. */
public record ModelName(String id) {

    public record Adapter(Supplier<List<String>> models) implements ArgumentAdapter<ModelName> {

        @Override
        public ModelName parse(CommandSender sender, String input) {
            return models.get().stream()
                    .filter(model -> model.equalsIgnoreCase(input))
                    .findFirst()
                    .map(ModelName::new)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown model '"
                            + input.replace("&", "").replace("§", "")
                            + "'. See /builder models, or add it to config.yml."));
        }

        @Override
        public List<String> suggest(CommandSender sender, String currentInput) {
            return models.get().stream()
                    .filter(model -> model.regionMatches(true, 0, currentInput, 0, currentInput.length()))
                    .toList();
        }
    }
}
