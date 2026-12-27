package dev.stevanoac.builder;

import java.util.Map;

/** What to design, and with which model. Objects are the user's own builds the model may place, by name. */
record DesignRequest(String model, String description, int maxSize, long maxBlocks, Map<String, SavedObject> objects) {
}
