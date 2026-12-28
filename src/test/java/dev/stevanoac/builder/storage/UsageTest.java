package dev.stevanoac.builder.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UsageTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 31);

    @TempDir
    Path folder;

    private Usage usage() {
        return new Usage(folder.resolve("usage.yml").toFile());
    }

    @Test
    void addsUpPerModelAcrossRestartsAndStartsOverEachDay() {
        assertEquals("Today with gemini-3.8-flash: 1 request, 1,500 tokens.", usage().add("gemini-3.8-flash", 1500, DAY));
        assertEquals("Today with gpt: 1 request, 7 tokens.", usage().add("gpt", 7, DAY));
        assertEquals("Today with gemini-3.8-flash: 2 requests, 2,000 tokens.", usage().add("gemini-3.8-flash", 500, DAY));
        assertEquals("Today with gpt: 1 request, 5 tokens.", usage().add("gpt", 5, DAY.plusDays(1)));
        assertEquals("Today with gemini-3.8-flash: 1 request, 1 tokens.", usage().add("gemini-3.8-flash", 1, DAY.plusDays(1)));
    }

    @Test
    void listsTodaysTotals() {
        assertEquals("Nothing used today.", usage().today(DAY));
        usage().add("gemini-3.8-flash", 1500, DAY);
        usage().add("gpt", 7, DAY);
        assertEquals("Today with gemini-3.8-flash: 1 request, 1,500 tokens.\nToday with gpt: 1 request, 7 tokens.", usage().today(DAY));
        assertEquals("Nothing used today.", usage().today(DAY.plusDays(1)));
    }

    @Test
    void aBrokenFileStartsOver() throws IOException {
        Files.writeString(folder.resolve("usage.yml"), "date: \"oops");
        assertEquals("Today with gpt: 1 request, 7 tokens.", usage().add("gpt", 7, DAY));
        assertEquals("Today with gpt: 2 requests, 14 tokens.", usage().add("gpt", 7, DAY));
    }
}
