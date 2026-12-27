package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.error.BuildException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DescriptionsTest {

    @TempDir
    Path folder;

    private Path file;
    private Descriptions descriptions;

    private final SavedObject ship = object("oak_planks");
    private final SavedObject changedShip = object("spruce_planks");

    @BeforeEach
    void setUp() {
        file = folder.resolve("descriptions.yml");
        descriptions = new Descriptions(file.toFile());
    }

    private static SavedObject object(String block) {
        return new SavedObject(1, 1, 1, List.of(new SavedObject.Cell(0, 0, 0, block)));
    }

    private String described(SavedObject object) throws BuildException {
        return new Descriptions(file.toFile()).applyTo(Map.of("ship", object)).get("ship").description();
    }

    @Test
    void aiTextIsFoundAgainUntilTheObjectChanges() throws Exception {
        assertEquals(Set.of("ship"), descriptions.missing(Map.of("ship", ship)).keySet());
        assertEquals("", described(ship));

        descriptions.save(Map.of("ship", ship), Map.of("ship", "A small ship"));
        System.out.println(Files.readString(file));

        assertEquals("A small ship", described(ship));
        assertTrue(new Descriptions(file.toFile()).missing(Map.of("ship", ship)).isEmpty());
        // Applying a description doesn't make the object look changed.
        assertTrue(descriptions.missing(descriptions.applyTo(Map.of("ship", ship))).isEmpty());
        assertEquals(Set.of("ship"), descriptions.missing(Map.of("ship", changedShip)).keySet());

        descriptions.save(Map.of("ship", changedShip), Map.of("ship", "A spruce ship"));
        assertEquals("A spruce ship", described(changedShip));
        assertTrue(descriptions.missing(Map.of("ship", changedShip)).isEmpty());
    }

    @Test
    void editedAiTextIsNeverReplaced() throws Exception {
        descriptions.save(Map.of("ship", ship), Map.of("ship", "A small ship"));
        Files.writeString(file, Files.readString(file).replace("A small ship", "My  ship"));

        assertKept("My ship");
    }

    @Test
    void plainStringAndEntryWithoutAiAreTheUsers() throws Exception {
        for (String yaml : List.of("ship: Mine\n", "ship:\n  description: Mine\n",
                "ship:\n  description: Mine\n  ai: nonsense\n", "\uFEFFship: Mine\n")) {
            Files.writeString(file, yaml);
            assertKept("Mine");
        }
    }

    private void assertKept(String text) throws Exception {
        String before = Files.readString(file);
        assertTrue(descriptions.missing(Map.of("ship", ship)).isEmpty());
        assertTrue(descriptions.missing(Map.of("ship", changedShip)).isEmpty());
        descriptions.save(Map.of("ship", changedShip), Map.of("ship", "AI text"));
        assertEquals(before, Files.readString(file));
        assertEquals(text, described(changedShip));
    }

    @Test
    void anEditMadeWhileTheAiWasWritingWins() throws Exception {
        assertEquals(1, descriptions.missing(Map.of("ship", ship)).size());
        Files.writeString(file, "ship: Mine\n");

        descriptions.save(Map.of("ship", ship), Map.of("ship", "AI text"));

        assertEquals("Mine", described(ship));
    }

    @Test
    void blankIsMissingAndCanBeWritten() throws Exception {
        for (String yaml : List.of("ship: ''\n", "ship:\n", "ship:\n  description: '  '\n", "ship:\n  ai: 1-2\n")) {
            Files.writeString(file, yaml);
            assertEquals(1, descriptions.missing(Map.of("ship", ship)).size(), yaml);
            descriptions.save(Map.of("ship", ship), Map.of("ship", "AI text"));
            assertEquals("AI text", described(ship), yaml);
        }
    }

    @Test
    void specialNamesRoundTrip() throws Exception {
        Map<String, SavedObject> objects = new LinkedHashMap<>();
        Map<String, String> written = new LinkedHashMap<>();
        for (String name : List.of("ship v1.2", "tree.schematic", "no", "123", "null", "a: b #c", "- x", "[y]", "caf\u00e9")) {
            objects.put(name, ship);
            written.put(name, "About " + name);
        }
        descriptions.save(objects, written);

        Descriptions again = new Descriptions(file.toFile());
        assertTrue(again.missing(objects).isEmpty());
        again.applyTo(objects).forEach((name, object) -> assertEquals("About " + name, object.description()));
    }

    @Test
    void commentsAndOtherEntriesAreKept() throws Exception {
        Files.writeString(file, "# my notes\ngone: An object I deleted\n# about the ship\nship: ''\n");

        descriptions.save(Map.of("ship", ship), Map.of("ship", "AI text"));

        String saved = Files.readString(file);
        assertTrue(saved.contains("# my notes"), saved);
        assertTrue(saved.contains("# about the ship"), saved);
        assertTrue(saved.contains("gone: An object I deleted"), saved);
    }

    @Test
    void aMistakeStopsSavingAndLeavesTheFile() throws Exception {
        for (String yaml : List.of("ship: Mine\nbad: [\n", "just some words\n", "- a list\n")) {
            Files.writeString(file, yaml);
            byte[] before = Files.readAllBytes(file);

            BuildException e = assertThrows(BuildException.class,
                    () -> descriptions.save(Map.of("other", ship), Map.of("other", "AI text")));

            assertTrue(e.getMessage().startsWith("descriptions.yml has a mistake"), e.getMessage());
            assertThrows(BuildException.class, () -> descriptions.missing(Map.of("ship", ship)));
            assertArrayEquals(before, Files.readAllBytes(file));
        }
        Files.writeString(file, "a: one\nb: two: three\n");
        assertEquals("descriptions.yml has a mistake on line 2. Fix it, then try again.",
                assertThrows(BuildException.class, () -> described(ship)).getMessage());
    }

    @Test
    void textThatIsNotUtf8IsNotOverwritten() throws IOException {
        byte[] before = {'s', 'h', 'i', 'p', ':', ' ', (byte) 0xe9, '\n'};
        Files.write(file, before);

        assertThrows(BuildException.class, () -> descriptions.save(Map.of("a", ship), Map.of("a", "AI text")));

        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    void longOrManyLinedTextBecomesOneShortLine() throws Exception {
        Files.writeString(file, "ship:\n  description: |\n    A ship\n\n    with\ta mast\n");
        assertEquals("A ship with a mast", described(ship));

        Files.delete(file);
        descriptions.save(Map.of("ship", ship), Map.of("ship", "word ".repeat(100)));
        assertTrue(described(ship).length() <= 300);
        assertTrue(Files.readString(file).contains("description: " + described(ship) + "\n"));
        assertTrue(descriptions.missing(Map.of("ship", ship)).isEmpty());
    }

    @Test
    void aMissingFileIsEmptyAndNothingToSaveCreatesNone() throws Exception {
        assertEquals("", described(ship));
        descriptions.save(Map.of("ship", ship), Map.of());
        assertTrue(!new File(file.toString()).exists());
    }

    @Test
    void aBrokenFileStillLetsObjectsLoad() throws Exception {
        Files.writeString(file, "bad: [\n");
        var problems = new java.util.ArrayList<String>();

        new ObjectFolder(folder.toFile(), descriptions).load(8, problems::add);

        assertEquals(1, problems.size());
    }
}
