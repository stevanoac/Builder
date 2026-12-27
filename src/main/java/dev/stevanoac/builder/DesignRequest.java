package dev.stevanoac.builder;

/** What to design, and with which model. */
record DesignRequest(String model, String description, int maxSize, long maxBlocks) {
}
