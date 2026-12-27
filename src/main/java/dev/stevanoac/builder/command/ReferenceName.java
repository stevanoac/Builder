package dev.stevanoac.builder.command;

import dev.stevanoac.builder.storage.ReferenceFolder;
import dev.stevanoac.commando.adapter.ArgumentAdapter;
import org.bukkit.command.CommandSender;

import java.util.List;

/** A folder in plugins/Builder/references. */
public record ReferenceName(String folder) {

    public record Adapter(ReferenceFolder references) implements ArgumentAdapter<ReferenceName> {

        @Override
        public ReferenceName parse(CommandSender sender, String input) {
            List<String> names = references.names();
            return names.stream()
                    .filter(name -> name.equalsIgnoreCase(input))
                    .findFirst()
                    .map(ReferenceName::new)
                    .orElseThrow(() -> new IllegalArgumentException(names.isEmpty()
                            ? "No references yet. Make a folder in plugins/Builder/references and put pictures or schematics in it."
                            : "No reference folder with that name. You have: " + String.join(", ", names)));
        }

        @Override
        public List<String> suggest(CommandSender sender, String currentInput) {
            // A name with spaces can't be typed as one argument.
            return references.names().stream()
                    .filter(name -> !name.contains(" ") && name.regionMatches(true, 0, currentInput, 0, currentInput.length()))
                    .toList();
        }
    }
}
