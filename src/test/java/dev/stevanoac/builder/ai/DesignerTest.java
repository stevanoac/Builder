package dev.stevanoac.builder.ai;

import dev.stevanoac.builder.ai.provider.Provider;
import dev.stevanoac.builder.ai.request.DesignRequest;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(8)
class DesignerTest {

    private static final DesignRequest REQUEST = new DesignRequest("model", "a hut", 10, 200, Map.of());

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final AtomicInteger calls = new AtomicInteger();
    private final Designer designer = new Designer(Duration.ofMillis(1), Duration.ofMillis(1), Duration.ofMillis(1));

    @AfterEach
    void cleanUp() {
        designer.close();
    }

    private static BuildException failure(CompletableFuture<String> design) {
        ExecutionException e = assertThrows(ExecutionException.class, () -> design.get(5, TimeUnit.SECONDS));
        return assertInstanceOf(BuildException.class, e.getCause());
    }

    private Provider failing(Exception failure) {
        return (request, log) -> {
            calls.incrementAndGet();
            if (failure instanceof IOException io) {
                throw io;
            }
            throw (BuildException) failure;
        };
    }

    @Test
    void retriesThenSucceeds() throws Exception {
        Provider provider = (request, out) -> {
            if (calls.incrementAndGet() < 3) {
                throw new UnavailableException("Busy.", true);
            }
            return "{}";
        };

        assertEquals("{}", designer.design(provider, REQUEST, log::add, log::add).get(5, TimeUnit.SECONDS));
        assertEquals(3, calls.get());
        assertEquals("Busy. Trying again in 0 s (attempt 2 of 4).", log.getFirst());
    }

    @Test
    void givesUpAfterTheDelays() {
        UnavailableException busy = new UnavailableException("Busy.", true);

        assertEquals(busy, failure(designer.design(failing(busy), REQUEST, log::add, log::add)));
        assertEquals(4, calls.get());
    }

    @Test
    void retriesNetworkFailures() {
        BuildException e = failure(designer.design(failing(new IOException("reset")), REQUEST, log::add, log::add));

        assertTrue(e.getMessage().contains("reset"), e.getMessage());
        assertEquals(4, calls.get());
    }

    @Test
    void doesNotRetryWhatCannotHelp() {
        failure(designer.design(failing(new UnavailableException("Limit.", false)), REQUEST, log::add, log::add));
        failure(designer.design(failing(new BuildException("Bad key.")), REQUEST, log::add, log::add));

        assertEquals(2, calls.get());
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void closeEndsAWait() throws Exception {
        Designer slow = new Designer(Duration.ofMinutes(1));
        CountDownLatch waiting = new CountDownLatch(1);
        CompletableFuture<String> design = slow.design(failing(new UnavailableException("Busy.", true)), REQUEST,
                log::add, line -> waiting.countDown());
        assertTrue(waiting.await(5, TimeUnit.SECONDS));

        slow.close();

        failure(design);
        assertEquals(1, calls.get());
    }
}
