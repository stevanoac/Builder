package dev.stevanoac.builder;

import java.util.List;
import java.util.Map;

/**
 * What to design, and with which model. Objects are the user's own builds the model may place, by name.
 * {@code revision} is null for a new build.
 */
record DesignRequest(String model, String description, int maxSize, long maxBlocks, Map<String, SavedObject> objects,
                     Revision revision) {

    /** An earlier design to correct. {@code feedback} is empty when the model should find the mistakes itself. */
    record Revision(String design, String feedback, List<byte[]> pictures) {}

    DesignRequest(String model, String description, int maxSize, long maxBlocks, Map<String, SavedObject> objects) {
        this(model, description, maxSize, maxBlocks, objects, null);
    }
}
