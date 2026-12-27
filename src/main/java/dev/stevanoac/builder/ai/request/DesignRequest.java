package dev.stevanoac.builder.ai.request;

import com.google.gson.JsonObject;
import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.design.Sizes;
import dev.stevanoac.builder.error.BuildException;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * What to design, and with which model. Objects are the user's own builds the model may place, by name.
 * {@code revision} is null for a new build.
 */
public record DesignRequest(String model, String description, int maxSize, long maxBlocks, Map<String, SavedObject> objects,
                     Revision revision, List<Reference> references) implements ModelRequest {

    /** An earlier design to correct. {@code feedback} is empty when the model should find the mistakes itself. */
    public record Revision(String design, String feedback, List<byte[]> pictures) {}

    /** One file whose style to follow. {@code about} says what its pictures show. */
    public record Reference(String about, List<byte[]> pictures) {}

    public DesignRequest(String model, String description, int maxSize, long maxBlocks, Map<String, SavedObject> objects) {
        this(model, description, maxSize, maxBlocks, objects, null, List.of());
    }

    @Override
    public String instructions() {
        return Prompt.instructions(this);
    }

    @Override
    public String input() {
        return Prompt.input(this);
    }

    @Override
    public JsonObject schema() {
        return Prompt.schema();
    }

    @Override
    public void check(String piece) throws BuildException {
        Sizes.check(piece, maxSize);
    }

    /** Every PNG to send, in the order the prompt describes them: the current design first, then the references. */
    @Override
    public List<byte[]> pictures() {
        return Stream.concat(revision == null ? Stream.empty() : revision.pictures().stream(),
                references.stream().flatMap(reference -> reference.pictures().stream())).toList();
    }
}
