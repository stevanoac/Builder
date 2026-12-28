package dev.stevanoac.builder.ai;

import dev.stevanoac.builder.ai.provider.ModelStream;
import dev.stevanoac.builder.ai.provider.Provider;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Gets a design from a provider off the main thread, trying again while the model is unavailable. */
public final class Designer {

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Duration[] retryDelays;

    // Has to be public: other packages would silently get the one below, with no retries at all.
    public Designer() {
        this(Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofSeconds(30));
    }

    public Designer(Duration... retryDelays) {
        this.retryDelays = retryDelays.clone();
    }

    /**
     * Completes with the design JSON, or with a BuildException. {@code log} gets progress and {@code retrying} gets
     * each retry. Both are called from a background thread. Cancelling the result ends the request.
     */
    public CompletableFuture<String> design(Provider provider, ModelRequest request, Progress log,
                                     Consumer<String> retrying) {
        CompletableFuture<String> result = new CompletableFuture<>();
        Future<?> task = executor.submit(() -> {
            try {
                result.complete(attempts(provider, request, log, retrying));
            } catch (BuildException e) {
                result.completeExceptionally(e);
            } catch (InterruptedException e) {
                result.completeExceptionally(new BuildException("The design was stopped."));
            } catch (Exception e) {
                String cause = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                result.completeExceptionally(new BuildException("Couldn't get a design: " + cause));
            }
        });
        result.whenComplete((design, error) -> {
            if (result.isCancelled()) {
                task.cancel(true);
            }
        });
        return result;
    }

    private String attempts(Provider provider, ModelRequest request, Progress log, Consumer<String> retrying)
            throws BuildException, InterruptedException {
        for (int retries = 0; ; retries++) {
            UnavailableException failure;
            try {
                return provider.design(request, log);
            } catch (UnavailableException e) {
                failure = e;
            } catch (IOException e) {
                failure = ModelStream.unreachable("the model", e);
            }
            // Reading a reply reports an interruption as a broken connection.
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            if (!failure.retry || retries >= retryDelays.length || executor.isShutdown()) {
                throw failure;
            }
            retrying.accept(failure.getMessage() + " Trying again in " + retryDelays[retries].toSeconds()
                    + " s (attempt " + (retries + 2) + " of " + (retryDelays.length + 1) + ").");
            log.step(Progress.Step.RETRYING, "");
            Thread.sleep(retryDelays[retries]);
            log.step(Progress.Step.WAITING, "");
        }
    }

    /** Stops waits and running designs. */
    public void close() {
        executor.shutdownNow();
    }
}
