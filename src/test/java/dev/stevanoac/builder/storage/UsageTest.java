package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.error.BuildException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UsageTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 31);

    @TempDir
    Path folder;

    private Usage usage() {
        return new Usage(folder.resolve("usage.yml").toFile());
    }

    @Test
    void addsUpPerModelAcrossRestartsAndStartsOverEachDay() {
        assertEquals("Today with gemini-3.8-flash: 1 request, 1,500 tokens.", usage().add("gemini-3.8-flash", 1500, 0, DAY));
        assertEquals("Today with gpt: 1 request, 7 tokens.", usage().add("gpt", 7, 0, DAY));
        assertEquals("Today with gemini-3.8-flash: 2 requests, 2,000 tokens.", usage().add("gemini-3.8-flash", 500, 0, DAY));
        assertEquals("Today with gpt: 1 request, 5 tokens.", usage().add("gpt", 5, 0, DAY.plusDays(1)));
        assertEquals("Today with gemini-3.8-flash: 1 request, 1 tokens.", usage().add("gemini-3.8-flash", 1, 0, DAY.plusDays(1)));
    }

    @Test
    void sumsUpTodayAndAllTime() throws BuildException {
        assertEquals(new Usage.Summary("", 0, 0, 0, 0, 0, List.of()), usage().summary(DAY));
        usage().add("gpt-6.2", 7, 3, DAY);
        usage().add("gemini-3.8-flash", 1000, 500, DAY);
        usage().add("gemini-3.8-flash", 1, 1, DAY.plusDays(1));
        assertEquals(new Usage.Summary("2026-12-31", 3, 1008, 504, 1, 2, List.of("gemini-3.8-flash", "gpt-6.2")), usage().summary(DAY.plusDays(1)));
        assertEquals(0, usage().summary(DAY.plusDays(2)).requestsToday());
    }

    @Test
    void readsAFileFromBeforeAllTimeTotals() throws IOException, BuildException {
        Files.writeString(folder.resolve("usage.yml"), "date: '2026-12-31'\nrequests:\n  gpt-6.2: 4\ntokens:\n  gpt-6.2: 90\n");
        assertEquals(new Usage.Summary("2026-12-31", 4, 0, 0, 4, 90, List.of("gpt-6.2")), usage().summary(DAY));
        usage().add("gpt-6.2", 5, 5, DAY);
        assertEquals(new Usage.Summary("2026-12-31", 5, 5, 5, 5, 100, List.of("gpt-6.2")), usage().summary(DAY));
    }

    @Test
    void neverReplacesAFileItCannotReadOrSetAside() throws IOException {
        // A folder in its place can't be read, and the full folder at the other name can't be replaced.
        Files.createDirectory(folder.resolve("usage.yml"));
        Files.createDirectories(folder.resolve("usage-broken.yml/full"));
        assertTrue(usage().add("gpt", 7, 0, DAY).startsWith("Couldn't count this request."));
        assertTrue(Files.isDirectory(folder.resolve("usage.yml")));
    }

    @Test
    void aBrokenFileStartsOver() throws IOException {
        Files.writeString(folder.resolve("usage.yml"), "date: \"oops");
        assertThrows(BuildException.class, () -> usage().summary(DAY));
        assertEquals("Today with gpt: 1 request, 7 tokens.", usage().add("gpt", 7, 0, DAY));
        assertEquals("Today with gpt: 2 requests, 14 tokens.", usage().add("gpt", 7, 0, DAY));
        assertEquals("date: \"oops", Files.readString(folder.resolve("usage-broken.yml")));
    }
}
