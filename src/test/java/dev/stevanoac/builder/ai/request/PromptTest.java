package dev.stevanoac.builder.ai.request;

import dev.stevanoac.builder.design.SavedObject;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptTest {

    private static final List<byte[]> PICTURES = List.of(new byte[] {1});

    private static String input(String description, String design, String feedback, List<byte[]> pictures) {
        return Prompt.input(new DesignRequest("model", description, 10, 200, Map.of(),
                new DesignRequest.Revision(design, feedback, pictures), List.of()));
    }

    private static DesignRequest.Reference reference(String about, int pictures) {
        return new DesignRequest.Reference(about, Collections.nCopies(pictures, new byte[] {1}));
    }

    @Test
    void aNewBuildIsJustTheDescription() {
        assertEquals("a hut", Prompt.input(new DesignRequest("model", "a hut", 10, 200, Map.of())));
    }

    @Test
    void objectsAreListedWithTheirDescriptions() {
        List<SavedObject.Cell> cells = List.of(new SavedObject.Cell(0, 0, 0, "stone"));
        Map<String, SavedObject> objects = new java.util.LinkedHashMap<>();
        objects.put("well", new SavedObject(1, 2, 3, cells, "A 100% %s stone well."));
        objects.put("x1", new SavedObject(1, 2, 3, cells));
        String instructions = Prompt.instructions(new DesignRequest("model", "a hut", 10, 200, objects));
        assertTrue(instructions.contains("\"well\": 1x2x3, 100% stone. A 100% %s stone well.\n"), instructions);
        assertTrue(instructions.contains("\"x1\": 1x2x3, 100% stone\n"), instructions);
        assertTrue(instructions.contains("never judge by the name alone"), instructions);
    }

    @Test
    void feedbackComesFirst() {
        String input = input("a hut", "{\"name\":\"Hut\"}", "a taller roof", PICTURES);
        assertTrue(input.contains("a hut"), input);
        assertTrue(input.contains("{\"name\":\"Hut\"}"), input);
        assertTrue(input.contains("north up"), input);
        assertTrue(input.contains("The user asks:\na taller roof"), input);
        assertTrue(input.contains("complete corrected design"), input);
        assertFalse(input.contains("find real mistakes"), input);
    }

    @Test
    void withoutFeedbackTheModelLooksForMistakes() {
        String input = input("a hut", "{}", "", PICTURES);
        assertTrue(input.contains("Compare the pictures of the current design with the request"), input);
        assertFalse(input.contains("The user asks"), input);
        assertTrue(input.contains("complete corrected design"), input);
    }

    @Test
    void withoutPicturesNoneAreMentioned() {
        for (String feedback : List.of("", "a taller roof")) {
            String input = input("a hut", "{}", feedback, List.of());
            assertFalse(input.toLowerCase().contains("picture"), input);
        }
    }

    @Test
    void referencesFollowTheDescriptionWithTheirPictureNumbers() {
        String input = Prompt.input(new DesignRequest("model", "a hut", 10, 200, Map.of(), null,
                List.of(reference("a photo", 1), reference("a schematic 100% %s", 2))));
        assertTrue(input.startsWith("a hut\n\nStyle references"), input);
        assertTrue(input.contains("Reference 1 (picture 1): a photo\n"), input);
        assertTrue(input.contains("Reference 2 (pictures 2 and 3): a schematic 100% %s\n"), input);
        assertTrue(input.contains("style only"), input);
        assertFalse(input.contains("current design"), input);
    }

    @Test
    void aRevisionNumbersReferencesAfterItsOwnPictures() {
        String input = Prompt.input(new DesignRequest("model", "a hut", 10, 200, Map.of(),
                new DesignRequest.Revision("{}", "", Collections.nCopies(4, new byte[] {1})),
                List.of(reference("a schematic", 2))));
        int section = input.indexOf("Style references");
        assertTrue(input.indexOf("north up") < section && section < input.indexOf("What to do:"), input);
        assertTrue(input.contains("Reference 1 (pictures 5 and 6): a schematic\n"), input);
        assertTrue(input.contains("bring it closer"), input);
    }

    @Test
    void percentSignsAndQuotesSurvive() {
        String input = input("a \"100%\" hut %s", "{\"name\":\"%d\"}", "50% \"bigger\" %n", PICTURES);
        assertTrue(input.contains("a \"100%\" hut %s"), input);
        assertTrue(input.contains("{\"name\":\"%d\"}"), input);
        assertTrue(input.contains("50% \"bigger\" %n"), input);
    }
}
