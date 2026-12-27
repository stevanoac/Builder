package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.error.BuildException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class YamlFileTest {

    @TempDir
    Path folder;

    @Test
    void mistakesNeverRepeatTheFile() throws IOException {
        Path keys = folder.resolve("keys.yml");
        for (String text : new String[]{"# Keys\ngoogle: \"my-secret", "# Keys\ngoogle: my-secret: x", "# Keys\ngoogle: \"my-secret\" my-secret"}) {
            Files.writeString(keys, text);
            BuildException e = assertThrows(BuildException.class, () -> YamlFile.read(keys));
            StringWriter everything = new StringWriter();
            e.printStackTrace(new PrintWriter(everything));
            assertFalse(everything.toString().contains("my-secret"), text);
        }
    }

    @Test
    void readsKeysAndMissingFiles() throws Exception {
        Path keys = folder.resolve("keys.yml");
        assertEquals("", YamlFile.read(keys).getString("google", ""));
        Files.writeString(keys, "google: \"my-secret\"");
        assertEquals("my-secret", YamlFile.read(keys).getString("google", ""));
    }
}
