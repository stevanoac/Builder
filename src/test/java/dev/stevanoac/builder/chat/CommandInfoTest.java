package dev.stevanoac.builder.chat;

import dev.stevanoac.builder.command.BuildCommand;
import dev.stevanoac.builder.command.BuilderCommand;
import dev.stevanoac.commando.annotation.Command;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CommandInfoTest {

    @Test
    void explainsEveryCommand() {
        Set<String> real = Stream.of(BuildCommand.class, BuilderCommand.class).flatMap(type -> {
            String name = "/" + type.getAnnotation(Command.class).name();
            return Arrays.stream(type.getDeclaredMethods()).map(method -> method.getAnnotation(Command.class)).filter(Objects::nonNull)
                    .map(command -> name + " " + command.name());
        }).collect(Collectors.toCollection(TreeSet::new));
        real.add("/build");
        assertEquals(real, CommandInfo.ALL.stream().map(CommandInfo::fixed).collect(Collectors.toCollection(TreeSet::new)));
    }
}
