package dev.stevanoac.builder;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptTest {

    private static final List<byte[]> PICTURES = List.of(new byte[] {1});

    private static String input(String description, String design, String feedback, List<byte[]> pictures) {
        return Prompt.input(new DesignRequest("model", description, 10, 200, Map.of(),
                new DesignRequest.Revision(design, feedback, pictures)));
    }

    @Test
    void aNewBuildIsJustTheDescription() {
        assertEquals("a hut", Prompt.input(new DesignRequest("model", "a hut", 10, 200, Map.of())));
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
        assertTrue(input.contains("Compare the pictures with the request"), input);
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
    void percentSignsAndQuotesSurvive() {
        String input = input("a \"100%\" hut %s", "{\"name\":\"%d\"}", "50% \"bigger\" %n", PICTURES);
        assertTrue(input.contains("a \"100%\" hut %s"), input);
        assertTrue(input.contains("{\"name\":\"%d\"}"), input);
        assertTrue(input.contains("50% \"bigger\" %n"), input);
    }
}
