package dev.stevanoac.builder.command;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SettingsWindowTest {

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {"100000;100000", "100,000;100000", "1.000.000;1000000", "' 50 000 ';50000", "0;0", "-5;0", "1.5;0",
            "1,2;0", "many;0", "'';0", "99999999999999999999;0"})
    void readsNumbersAsPeopleTypeThem(String text, long number) {
        assertEquals(number, SettingsWindow.number(text));
    }

    @ParameterizedTest
    @CsvSource({"PT59S,0m", "PT2H5M,2h 5m", "PT75H,3d 3h"})
    void writesHowLongItRuns(Duration time, String text) {
        assertEquals(text, SettingsWindow.duration(time));
    }
}
