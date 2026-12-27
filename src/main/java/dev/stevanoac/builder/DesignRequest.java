package dev.stevanoac.builder;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * What to design, and with which model. Objects are the user's own builds the model may place, by name.
 * {@code revision} is null for a new build.
 */
record DesignRequest(String model, String description, int maxSize, long maxBlocks, Map<String, SavedObject> objects,
                     Revision revision, List<Reference> references) {

    /** An earlier design to correct. {@code feedback} is empty when the model should find the mistakes itself. */
    record Revision(String design, String feedback, List<byte[]> pictures) {}

    /** One file whose style to follow. {@code about} says what its pictures show. */
    record Reference(String about, List<byte[]> pictures) {}

    DesignRequest(String model, String description, int maxSize, long maxBlocks, Map<String, SavedObject> objects) {
        this(model, description, maxSize, maxBlocks, objects, null, List.of());
    }

    /** Every PNG to send, in the order the prompt describes them: the current design first, then the references. */
    List<byte[]> pictures() {
        return Stream.concat(revision == null ? Stream.empty() : revision.pictures().stream(),
                references.stream().flatMap(reference -> reference.pictures().stream())).toList();
    }
}
