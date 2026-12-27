package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.ai.request.DesignRequest;
import dev.stevanoac.builder.error.BuildException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceFolderTest {

    @TempDir
    Path temp;

    private final List<String> problems = new ArrayList<>();
    private Path root, castle;

    @BeforeEach
    void folders() throws IOException {
        root = Files.createDirectory(temp.resolve("references"));
        castle = Files.createDirectory(root.resolve("Castle"));
    }

    private List<DesignRequest.Reference> load(String name) throws BuildException {
        return new ReferenceFolder(root.toFile()).load(name, block -> 0, problems::add);
    }

    private void write(String file, int width, int height, int type, String format) throws IOException {
        assertTrue(ImageIO.write(new BufferedImage(width, height, type), format, castle.resolve(file).toFile()));
    }

    private static BufferedImage decode(DesignRequest.Reference reference) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(reference.pictures().getFirst()));
    }

    @Test
    void shrinksKeepingTheShape() throws Exception {
        write("wide.png", 4000, 1000, BufferedImage.TYPE_INT_RGB, "png");
        write("tall.png", 700, 1500, BufferedImage.TYPE_INT_RGB, "png");
        List<DesignRequest.Reference> references = load("Castle");
        BufferedImage tall = decode(references.get(0)), wide = decode(references.get(1));
        assertEquals(List.of(478, 1024, 1024, 256),
                List.of(tall.getWidth(), tall.getHeight(), wide.getWidth(), wide.getHeight()));
        assertEquals("a picture", references.getFirst().about());
    }

    @Test
    void skipsHugePictures() throws Exception {
        write("huge.png", 10_000, 5_001, BufferedImage.TYPE_BYTE_BINARY, "png");
        write("small.png", 30, 20, BufferedImage.TYPE_INT_RGB, "png");
        assertEquals(1, load("Castle").size());
        assertEquals(List.of("Skipped reference huge.png: it has more than 50 million pixels"), problems);
    }

    @Test
    void doesNotEnlarge() throws Exception {
        write("small.PNG", 30, 20, BufferedImage.TYPE_INT_RGB, "png");
        BufferedImage image = decode(load("Castle").getFirst());
        assertEquals(List.of(30, 20), List.of(image.getWidth(), image.getHeight()));
    }

    @Test
    void jpgBecomesPng() throws Exception {
        write("photo.JPeG", 30, 20, BufferedImage.TYPE_INT_RGB, "jpg");
        byte[] sent = load("Castle").getFirst().pictures().getFirst();
        assertArrayEquals(new byte[]{(byte) 0x89, 'P', 'N', 'G'}, java.util.Arrays.copyOf(sent, 4));
    }

    @Test
    void transparencyBecomesWhite() throws Exception {
        write("clear.png", 2000, 2000, BufferedImage.TYPE_INT_ARGB, "png");
        assertEquals(0xFFFFFFFF, decode(load("Castle").getFirst()).getRGB(500, 500));
    }

    @Test
    void usesTheFirstFourAndSaysSoOnce() throws Exception {
        for (int i = 1; i <= 6; i++) {
            write(i + ".png", i, i, BufferedImage.TYPE_INT_RGB, "png");
        }
        List<DesignRequest.Reference> references = load("Castle");
        assertEquals(4, references.size());
        assertEquals(4, decode(references.getLast()).getWidth());
        assertEquals(List.of("Only the first 4 references are used. There are 6 in the folder."), problems);
    }

    @Test
    void skipsABrokenPicture() throws Exception {
        Files.writeString(castle.resolve("broken.png"), "not a picture");
        write("good.png", 5, 5, BufferedImage.TYPE_INT_RGB, "png");
        assertEquals(1, load("Castle").size());
        assertEquals(List.of("Skipped reference broken.png: it isn't a readable picture"), problems);
    }

    @Test
    void asksToConvertWebpAndGifAndIgnoresOtherFiles() throws Exception {
        for (String file : List.of("a.webp", "b.GIF", "notes.txt")) {
            Files.writeString(castle.resolve(file), "x");
        }
        write("good.png", 5, 5, BufferedImage.TYPE_INT_RGB, "png");
        assertEquals(1, load("Castle").size());
        assertEquals(List.of("Skipped reference a.webp: save it as PNG or JPG.",
                "Skipped reference b.GIF: save it as PNG or JPG."), problems);
    }

    @Test
    void emptyAndMissingFolders() {
        assertTrue(assertThrows(BuildException.class, () -> load("Castle")).getMessage().contains("no usable files"));
        assertTrue(assertThrows(BuildException.class, () -> load("tower")).getMessage().contains("no reference folder"));
        assertEquals(List.of(), new ReferenceFolder(new File(temp.toFile(), "nothing")).names());
    }

    @Test
    void namesAreSortedAndMatchedIgnoringCase() throws Exception {
        Files.createDirectory(root.resolve("Barn"));
        write("good.png", 5, 5, BufferedImage.TYPE_INT_RGB, "png");
        assertEquals(List.of("Barn", "Castle"), new ReferenceFolder(root.toFile()).names());
        assertEquals(1, load("cASTLE").size());
    }

    @Test
    void cannotLeaveTheFolder() throws Exception {
        write("good.png", 5, 5, BufferedImage.TYPE_INT_RGB, "png");
        for (String name : List.of("..", "../references/Castle", "Castle/../Castle", castle.toAbsolutePath().toString(), "")) {
            assertThrows(BuildException.class, () -> load(name), name);
        }
    }
}
