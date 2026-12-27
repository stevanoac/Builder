package dev.stevanoac.builder.ai.request;

import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.error.BuildException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DescribeRequestTest {

    private static final SavedObject OBJECT =
            new SavedObject(1, 2, 3, List.of(new SavedObject.Cell(0, 0, 0, "minecraft:stone")));

    private static DescribeRequest.Item item(String name, int pictures) {
        return new DescribeRequest.Item(name, OBJECT,
                java.util.stream.IntStream.range(0, pictures).mapToObj(i -> new byte[] {(byte) i}).toList());
    }

    private static final DescribeRequest REQUEST =
            new DescribeRequest("model", List.of(item("oak", 2), item("100% %s", 0), item("c", 1), item("d", 3)));

    @Test
    void numbersObjectsAndTheirPictures() {
        String input = REQUEST.input();
        assertTrue(input.contains("\n1. File \"oak\": 1x2x3, 100% stone. Pictures 1 and 2."), input);
        assertTrue(input.contains("\n2. File \"100% %s\": 1x2x3, 100% stone. No pictures."), input);
        assertTrue(input.contains("\n3. File \"c\": 1x2x3, 100% stone. Picture 3."), input);
        assertTrue(input.endsWith("\n4. File \"d\": 1x2x3, 100% stone. Pictures 4 to 6."), input);
        assertEquals(6, REQUEST.pictures().size());
    }

    @Test
    void readsDescriptionsInItemOrder() throws BuildException {
        Map<String, String> parsed = REQUEST.parse("""
                {"descriptions": [
                  {"number": 3, "description": "  A\\nsmall\\thut.\\u2028 "},
                  {"number": 1, "description": "  "},
                  {"number": 1, "description": "An oak."},
                  {"number": 1, "description": "Again."},
                  {"number": 0, "description": "x"},
                  {"number": 5, "description": "x"}]}""");
        assertEquals(List.of("oak", "c"), List.copyOf(parsed.keySet()));
        assertEquals("An oak.", parsed.get("oak"));
        assertEquals("A small hut.", parsed.get("c"));
    }

    @Test
    void cutsLongDescriptions() throws BuildException {
        String parsed = REQUEST.parse("{\"descriptions\": [{\"number\": 1, \"description\": \""
                + "a".repeat(299) + "\\uD83C\\uDF33 more\"}]}").get("oak");
        assertEquals("a".repeat(299), parsed);
    }

    @Test
    void rejectsUnusableAnswers() {
        for (String answer : List.of("", "no", "[]", "{}", "{\"descriptions\": []}", "{\"descriptions\": [1]}",
                "{\"descriptions\": [{\"number\": 9, \"description\": \"x\"}]}")) {
            BuildException e = assertThrows(BuildException.class, () -> REQUEST.parse(answer), answer);
            assertEquals("The model's descriptions couldn't be read. Try again.", e.getMessage());
        }
    }
}