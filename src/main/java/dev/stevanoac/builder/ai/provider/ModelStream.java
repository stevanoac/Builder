package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.request.ModelRequest;
import dev.stevanoac.builder.design.Sizes;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** The HTTP side of every provider: one client, server-sent events, and time limits. */
public final class ModelStream {

    /** Handles one event. Returns the design to finish, or null to keep reading. */
    interface Events {
        String on(JsonObject event) throws BuildException;
    }

    /** Turns a reply other than HTTP 200 into the exception to throw. */
    interface Errors {
        BuildException explain(int status, String body);
    }

    private interface Body {
        String read(BufferedReader lines, Watchdog watchdog) throws BuildException, IOException;
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final Duration idleLimit;
    private final Duration totalLimit;

    public ModelStream(Duration idleLimit, Duration totalLimit) {
        this.idleLimit = idleLimit;
        this.totalLimit = totalLimit;
    }

    /** Sends the request and feeds each event to {@code events} until it returns the design. */
    String stream(String name, HttpRequest.Builder request, Errors errors, Consumer<String> log, Events events)
            throws BuildException, InterruptedException {
        try {
            return exchange(name, request, errors, (lines, watchdog) -> {
                log.accept("Connected to " + name + ", waiting for the design.");
                try {
                    for (String line; (line = lines.readLine()) != null; ) {
                        watchdog.lastLine = System.nanoTime();
                        if (!line.startsWith("data:")) {
                            continue;
                        }
                        String data = line.substring(5).strip();
                        if (data.isEmpty() || data.equals("[DONE]")) {
                            continue;
                        }
                        try {
                            String design = events.on(JsonParser.parseString(data).getAsJsonObject());
                            if (design != null) {
                                return design;
                            }
                        } catch (RuntimeException e) {
                            log.accept("Couldn't read this part of the reply (" + e + "): "
                                    + data.substring(0, Math.min(300, data.length())));
                            throw new BuildException(name + " sent back something unexpected. Try again.");
                        }
                    }
                } catch (IOException e) {
                    watchdog.check();
                    log.accept("The reply broke off: " + cause(e));
                }
                watchdog.check();
                throw new UnavailableException(
                        "The connection to " + name + " closed before the design was finished.", true);
            });
        } catch (IOException | UncheckedIOException e) {
            throw unreachable(name, e);
        }
    }

    /** The body of a plain GET, under the same limits. */
    String get(String name, HttpRequest.Builder request, Errors errors)
            throws BuildException, IOException, InterruptedException {
        return exchange(name, request, errors, (lines, watchdog) -> {
            String body = lines.lines().collect(Collectors.joining("\n"));
            watchdog.check();
            return body;
        });
    }

    public static UnavailableException unreachable(String name, Exception e) {
        return new UnavailableException("Couldn't reach " + name + ": " + cause(e), true);
    }

    private static String cause(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    private String exchange(String name, HttpRequest.Builder request, Errors errors, Body body)
            throws BuildException, IOException, InterruptedException {
        long start = System.nanoTime();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request.timeout(idleLimit).build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpConnectTimeoutException e) {
            throw e;
        } catch (HttpTimeoutException e) {
            throw new UnavailableException(name + " didn't reply within " + idleLimit.toSeconds() + " seconds.", false);
        }

        try (InputStream stream = response.body();
             Watchdog watchdog = new Watchdog(name, stream, start)) {
            BufferedReader lines = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            try {
                if (response.statusCode() != 200) {
                    String error = lines.lines().collect(Collectors.joining("\n"));
                    watchdog.check();
                    throw errors.explain(response.statusCode(), error);
                }
                return body.read(lines, watchdog);
            } catch (IOException | UncheckedIOException e) {
                watchdog.check();
                throw e;
            }
        }
    }

    /** Ends running requests. */
    public void close() {
        http.shutdownNow();
    }

    /** The design as it arrives, with the progress lines every provider logs. */
    static final class Draft {

        private final String name;
        private final ModelRequest request;
        private final Progress log;
        private final long start = System.nanoTime();
        private final StringBuilder text = new StringBuilder();
        private long lastProgress;

        Draft(String name, ModelRequest request, Progress log) {
            this.name = name;
            this.request = request;
            this.log = log;
        }

        void thinking(String summary) {
            String line = summary.replace("**", "").lines().map(String::strip).filter(s -> !s.isEmpty()).findFirst().orElse("");
            log.step(Progress.Step.THINKING, line);
            if (!line.isEmpty()) {
                log.accept("Thinking: " + line);
            }
        }

        /** Throws as soon as the design can't be used, so the rest isn't waited for. */
        void append(String delta) throws BuildException {
            long now = System.nanoTime();
            if (text.isEmpty()) {
                log.accept(name + " started writing the design after " + seconds() + " s.");
                log.step(Progress.Step.WRITING, "");
                lastProgress = now;
            }
            // Overlaps the piece before, because a number may be split between the two.
            int from = Math.max(0, text.length() - Sizes.OVERLAP);
            text.append(delta);
            request.check(text.substring(from));
            log.wrote(delta);
            if (now - lastProgress >= Duration.ofSeconds(10).toNanos()) {
                log.accept("Still writing: " + text.length() + " characters so far.");
                lastProgress = now;
            }
        }

        String text() {
            return text.toString();
        }

        /** {@code usage} is null when the provider didn't report it. The other names are its fields. */
        void finished(JsonObject usage, String in, String out, JsonObject details, String thinking) {
            log.accept(name + " finished in " + seconds() + " s." + (usage == null ? ""
                    : " Tokens: " + count(usage, in) + " in, " + count(usage, out) + " out, "
                    + count(details, thinking) + " thinking."));
            if (usage != null) {
                long sent = number(usage, in);
                // The total also has the thinking, which not every provider counts as output.
                log.used(sent, usage.has("total_tokens") ? Math.max(0, usage.get("total_tokens").getAsLong() - sent) : number(usage, out));
            }
        }

        private static long number(JsonObject usage, String field) {
            return usage.has(field) ? usage.get(field).getAsLong() : 0;
        }

        private static String count(JsonObject usage, String field) {
            return usage != null && usage.has(field) ? usage.get(field).getAsString() : "?";
        }

        private long seconds() {
            return Duration.ofNanos(System.nanoTime() - start).toSeconds();
        }
    }

    /** Closes a response body that goes quiet or runs too long, which unblocks the reader. */
    private final class Watchdog implements AutoCloseable {

        volatile long lastLine = System.nanoTime();
        private volatile String reason;
        private final Thread thread;

        Watchdog(String name, InputStream stream, long start) {
            thread = Thread.startVirtualThread(() -> {
                try {
                    while (true) {
                        long now = System.nanoTime();
                        long idleLeft = idleLimit.toNanos() - (now - lastLine);
                        long totalLeft = totalLimit.toNanos() - (now - start);
                        if (idleLeft <= 0 || totalLeft <= 0) {
                            reason = totalLeft <= 0
                                    ? name + " took longer than " + totalLimit.toMinutes() + " minutes, so I stopped waiting."
                                    : name + " stopped responding: nothing arrived for " + idleLimit.toSeconds() + " seconds.";
                            stream.close();
                            return;
                        }
                        Thread.sleep(Duration.ofNanos(Math.min(idleLeft, totalLeft)));
                    }
                } catch (InterruptedException | IOException ignored) {
                    // Interrupted: the request is over. A failed close leaves nothing more to try.
                }
            });
        }

        void check() throws UnavailableException {
            if (reason != null) {
                throw new UnavailableException(reason, false);
            }
        }

        @Override
        public void close() {
            thread.interrupt();
        }
    }
}
