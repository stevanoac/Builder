package dev.stevanoac.builder.ai.provider;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** "Sign in with ChatGPT": OAuth with PKCE through a browser on this PC, so builds can use the player's plan. */
public final class ChatGptLogin implements Tokens {

    private static final String NEW_CLIENT = "dynamic_agent_client";
    private static final String PLAN_SCOPE = "chatgpt.tokens.use.direct";
    private static final String RESOURCE = "https://api.openai.com/v1";
    private static final String CALLBACK = "/auth/callback";
    static final String NOT_SIGNED_IN = "Sign in to ChatGPT first with /builder login.";
    private static final String EXPIRED = "Your ChatGPT sign-in has expired. Use /builder login to sign in again.";
    private static final String NO_PLAN =
            "ChatGPT plan use wasn't allowed. Use /builder login to sign in again and allow it.";
    private static final Set<String> TERMINAL = Set.of("invalid_grant", "invalid_refresh_token", "token_expired",
            "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused");
    private static final Gson GSON = new Gson();

    /** The saved file. Never changed once published; {@link #update} works on a copy. */
    private static final class Saved {
        String hostId, clientId, subject, email, idToken, accessToken, refreshToken, scope;
        long expiresAt;
        boolean declined;

        boolean planAllowed() {
            return scope != null && Arrays.asList(scope.split(" ")).contains(PLAN_SCOPE);
        }
    }

    public record Attempt(URI url, CompletableFuture<String> result) {}

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final SecureRandom random = new SecureRandom();
    // Separate from the file lock, so start() and signedIn() never wait behind a network call.
    private final Object refreshing = new Object();
    private final Path file;
    private final URI issuer;
    private volatile Saved saved;
    private volatile CompletableFuture<String> pending;

    public ChatGptLogin(Path file) {
        this(file, URI.create("https://auth.openai.com"));
    }

    ChatGptLogin(Path file, URI issuer) {
        this.file = file.toAbsolutePath();
        this.issuer = issuer;
        Saved loaded = null;
        try {
            loaded = GSON.fromJson(Files.readString(this.file), Saved.class);
        } catch (IOException | RuntimeException ignored) {
            // Missing or corrupt means signed out.
        }
        saved = loaded != null ? loaded : new Saved();
    }

    public synchronized Attempt start() throws IOException {
        cancel("A newer sign-in replaced this one.");
        if (saved.hostId == null) {
            update(s -> s.hostId = "urn:uuid:" + UUID.randomUUID());
        }
        Saved before = saved;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String redirect = "http://127.0.0.1:" + server.getAddress().getPort() + CALLBACK;
        String state = secret();
        String nonce = secret();
        String verifier = secret();
        String clientId = before.clientId != null ? before.clientId : NEW_CLIENT;

        Map<String, String> query = new LinkedHashMap<>();
        query.put("client_id", clientId);
        if (clientId.equals(NEW_CLIENT)) {
            query.put("agent_name_hint", "Builder for Minecraft");
        }
        query.put("ext_agent_host_id", before.hostId);
        query.put("response_type", "code");
        query.put("redirect_uri", redirect);
        query.put("scope", "openid profile email offline_access resource.invoke " + PLAN_SCOPE);
        query.put("resource", RESOURCE);
        query.put("state", state);
        query.put("nonce", nonce);
        query.put("code_challenge_method", "S256");
        query.put("code_challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(verifier)));
        if (before.declined || (before.refreshToken != null && !before.planAllowed())) {
            query.put("prompt", "consent");
        }

        CompletableFuture<String> result = new CompletableFuture<>();
        AtomicBoolean used = new AtomicBoolean();
        server.createContext(CALLBACK, exchange -> {
            Map<String, String> reply = parseQuery(exchange.getRequestURI().getRawQuery());
            boolean ours = exchange.getRequestURI().getPath().equals(CALLBACK)
                    && MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8),
                    reply.getOrDefault("state", "").getBytes(StandardCharsets.UTF_8));
            if (!ours || !used.compareAndSet(false, true)) {
                page(exchange, 400, "This isn't a sign-in Builder is waiting for.");
                return;
            }
            String email = null;
            BuildException failure = null;
            try {
                email = finish(reply, clientId, redirect, verifier, nonce, result);
            } catch (BuildException e) {
                failure = e;
            } catch (IOException e) {
                failure = unreachable(e);
            } catch (InterruptedException | GeneralSecurityException | RuntimeException e) {
                // The class name only: parser messages can quote tokens.
                failure = new BuildException("Sign-in failed (" + e.getClass().getSimpleName() + ").");
            }
            try {
                page(exchange, 200, failure == null ? "You're signed in. You can return to Minecraft."
                        : "Sign-in failed. Return to Minecraft to see why.");
            } finally {
                if (failure == null) {
                    result.complete(email);
                } else {
                    result.completeExceptionally(failure);
                }
            }
        });
        server.setExecutor(Thread::startVirtualThread);
        server.start();
        pending = result;
        result.whenComplete((email, error) -> server.stop(0));
        CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES, Thread::startVirtualThread).execute(() ->
                result.completeExceptionally(new BuildException("Sign-in timed out. Use /builder login to try again.")));

        return new Attempt(URI.create(issuer.resolve("/api/accounts/authorize") + "?" + form(query)), result);
    }

    /** Handles a callback whose state checked out, and returns the account's email. */
    private String finish(Map<String, String> reply, String sentClientId, String redirect, String verifier,
                          String nonce, CompletableFuture<String> result)
            throws BuildException, IOException, InterruptedException, GeneralSecurityException {
        String error = reply.get("error");
        if ("access_denied".equals(error)) {
            update(s -> s.declined = true);
            throw new BuildException("Sign-in was declined in the browser. Use /builder login to try again.");
        }
        if (error != null) {
            throw new BuildException("OpenAI couldn't sign you in (" + safe(error) + ").");
        }
        boolean first = sentClientId.equals(NEW_CLIENT);
        String clientId = reply.getOrDefault("client_id", first ? "" : sentClientId);
        if (clientId.isEmpty() || clientId.equals(NEW_CLIENT) || !first && !clientId.equals(sentClientId)) {
            throw new BuildException("OpenAI didn't finish registering Builder. Use /builder login to try again.");
        }
        String code = reply.get("code");
        if (code == null) {
            throw new BuildException("OpenAI didn't send a sign-in code. Use /builder login to try again.");
        }
        // Saved before the exchange, so a retry reuses this registration.
        update(s -> s.clientId = clientId);

        HttpResponse<String> response = post(issuer.resolve("/api/accounts/oauth/token"), Map.of(
                "grant_type", "authorization_code", "client_id", clientId, "code", code,
                "code_verifier", verifier, "redirect_uri", redirect, "resource", RESOURCE));
        if (response.statusCode() != 200) {
            throw new BuildException("OpenAI refused the sign-in (HTTP " + response.statusCode() + ", "
                    + errorCode(response.body()) + "). Use /builder login to try again.");
        }
        JsonObject tokens = object(response.body());
        String idToken = string(tokens, "id_token");
        String access = string(tokens, "access_token");
        String refresh = string(tokens, "refresh_token");
        if (idToken == null || access == null) {
            throw new BuildException("OpenAI's sign-in reply was missing tokens. Use /builder login to try again.");
        }
        JsonObject claims = verify(idToken, clientId, nonce);

        synchronized (refreshing) {
            if (result.isDone()) {
                throw new BuildException("That sign-in was cancelled.");
            }
            Saved next = new Saved();
            next.hostId = saved.hostId;
            next.clientId = clientId;
            next.subject = string(claims, "sub");
            next.email = string(claims, "email");
            next.idToken = idToken;
            next.accessToken = access;
            next.refreshToken = refresh;
            next.scope = string(tokens, "scope");
            next.expiresAt = expiry(tokens);
            next.declined = !next.planAllowed();
            store(next);
            if (next.declined) {
                throw new BuildException(NO_PLAN);
            }
            if (refresh == null) {
                throw new BuildException("OpenAI didn't allow Builder to stay signed in. Use /builder login again.");
            }
            return next.email != null ? next.email : "your account";
        }
    }

    private JsonObject verify(String idToken, String clientId, String nonce)
            throws BuildException, IOException, InterruptedException, GeneralSecurityException {
        String[] parts = idToken.split("\\.");
        check(parts.length == 3, "format");
        JsonObject header = object(decode(parts[0]));
        String kid = string(header, "kid");
        check("RS256".equals(string(header, "alg")) && kid != null, "algorithm");

        HttpResponse<String> response = get(issuer.resolve("/.well-known/jwks.json"));
        check(response.statusCode() == 200, "signing keys, HTTP " + response.statusCode());
        JsonObject key = null;
        for (JsonElement each : object(response.body()).getAsJsonArray("keys")) {
            if (kid.equals(string(each.getAsJsonObject(), "kid"))) {
                key = each.getAsJsonObject();
            }
        }
        check(key != null && "RSA".equals(string(key, "kty")), "unknown signing key");
        BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(string(key, "n")));
        check(modulus.bitLength() >= 2048, "weak signing key");
        BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(string(key, "e")));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent)));
        signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        check(signature.verify(Base64.getUrlDecoder().decode(parts[2])), "signature");

        JsonObject claims = object(decode(parts[1]));
        check(issuer.toString().equals(string(claims, "iss")), "issuer");
        JsonElement aud = claims.get("aud");
        check(aud != null, "audience");
        List<JsonElement> audiences = aud.isJsonArray() ? aud.getAsJsonArray().asList() : List.of(aud);
        check(audiences.stream().anyMatch(a -> a.getAsString().equals(clientId))
                && (audiences.size() == 1 || clientId.equals(string(claims, "azp"))), "audience");
        check(claims.has("exp") && claims.get("exp").getAsLong() > Instant.now().getEpochSecond() - 5, "expired");
        check(claims.has("iat"), "issue time");
        check(nonce.equals(string(claims, "nonce")), "nonce");
        check(string(claims, "sub") != null, "subject");
        return claims;
    }

    private static void check(boolean ok, String what) throws BuildException {
        if (!ok) {
            throw new BuildException("Couldn't verify OpenAI's identity token (" + what + "). Nothing was signed in.");
        }
    }

    @Override
    public boolean signedIn() {
        Saved now = saved;
        return now.refreshToken != null && now.planAllowed();
    }

    @Override
    public String accessToken() throws BuildException, IOException, InterruptedException {
        Saved now = require();
        if (fresh(now)) {
            return now.accessToken;
        }
        synchronized (refreshing) {
            now = require();
            return fresh(now) ? now.accessToken : refresh(now);
        }
    }

    @Override
    public String replace(String rejected) throws BuildException, IOException, InterruptedException {
        synchronized (refreshing) {
            Saved now = require();
            return now.accessToken.equals(rejected) ? refresh(now) : now.accessToken;
        }
    }

    private Saved require() throws BuildException {
        Saved now = saved;
        if (now.refreshToken == null || !now.planAllowed()) {
            throw new BuildException(NOT_SIGNED_IN);
        }
        return now;
    }

    private static boolean fresh(Saved s) {
        return s.expiresAt - Instant.now().getEpochSecond() > 300;
    }

    private String refresh(Saved now) throws BuildException, IOException, InterruptedException {
        HttpResponse<String> response;
        try {
            response = post(issuer.resolve("/api/accounts/oauth/token"), Map.of("grant_type", "refresh_token",
                    "client_id", now.clientId, "refresh_token", now.refreshToken, "resource", RESOURCE));
        } catch (IOException e) {
            throw unreachable(e);
        }
        int status = response.statusCode();
        if (status != 200) {
            String code = errorCode(response.body());
            String detail = "(HTTP " + status + ", " + code + ")";
            if (status >= 500 || status == 429) {
                throw new UnavailableException("ChatGPT couldn't refresh your sign-in " + detail + ".", true);
            }
            if (TERMINAL.contains(code)) {
                update(ChatGptLogin::clearTokens);
                throw new BuildException(EXPIRED);
            }
            throw new BuildException("OpenAI refused to refresh your ChatGPT sign-in " + detail + ".");
        }
        JsonObject tokens = object(response.body());
        String access = string(tokens, "access_token");
        if (access == null) {
            throw new BuildException("OpenAI's refresh reply had no access token.");
        }
        update(s -> {
            s.accessToken = access;
            s.expiresAt = expiry(tokens);
            if (string(tokens, "refresh_token") != null) {
                s.refreshToken = string(tokens, "refresh_token");
            }
            if (string(tokens, "scope") != null) {
                s.scope = string(tokens, "scope");
            }
        });
        if (!saved.planAllowed()) {
            throw new BuildException(NO_PLAN);
        }
        return access;
    }

    /** Clears the tokens here whatever happens, and says whether OpenAI confirmed revoking them. */
    public boolean signOut() throws IOException, InterruptedException {
        synchronized (refreshing) {
            cancel("Sign-in was cancelled by signing out.");
            Saved now = saved;
            try {
                return now.refreshToken == null || revoke(now);
            } finally {
                update(ChatGptLogin::clearTokens);
            }
        }
    }

    private boolean revoke(Saved now) throws InterruptedException {
        for (int attempt = 0; attempt < 3; attempt++) {
            Thread.sleep(Duration.ofSeconds(attempt));
            try {
                HttpResponse<String> discovery = get(issuer.resolve("/.well-known/openid-configuration"));
                int status = discovery.statusCode();
                if (status == 200) {
                    URI endpoint = URI.create(string(object(discovery.body()), "revocation_endpoint"));
                    if (!issuer.getHost().equalsIgnoreCase(endpoint.getHost())
                            || !issuer.getScheme().equalsIgnoreCase(endpoint.getScheme())) {
                        return false;
                    }
                    status = post(endpoint, Map.of("token", now.refreshToken,
                            "token_type_hint", "refresh_token", "client_id", now.clientId)).statusCode();
                    if (status == 200) {
                        return true;
                    }
                }
                if (status < 500) {
                    return false;
                }
            } catch (IOException e) {
                // Try again.
            } catch (BuildException | RuntimeException e) {
                return false;
            }
        }
        return false;
    }

    public void close() {
        cancel("Sign-in was cancelled.");
        http.shutdownNow();
    }

    private void cancel(String why) {
        CompletableFuture<String> attempt = pending;
        if (attempt != null) {
            attempt.completeExceptionally(new BuildException(why));
        }
    }

    private static void clearTokens(Saved s) {
        s.idToken = s.accessToken = s.refreshToken = s.scope = null;
        s.expiresAt = 0;
    }

    private synchronized void update(Consumer<Saved> change) throws IOException {
        Saved next = GSON.fromJson(GSON.toJson(saved), Saved.class);
        change.accept(next);
        store(next);
    }

    private synchronized void store(Saved next) throws IOException {
        // Memory first: rotated tokens must not be lost if the disk write fails.
        saved = next;
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "chatgpt", ".tmp");
        try {
            restrict(temp);
            Files.writeString(temp, GSON.toJson(next));
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AccessDeniedException e) {
            // The file is locked to the account that made it, so a new account can't replace it.
            if (Files.exists(file) && !Files.isReadable(file)) {
                throw new IOException(file.getFileName() + " belongs to another account on this PC, so it can't be opened or replaced. "
                        + "Unlock or delete plugins/Builder/" + file.getFileName() + " as administrator, then try again.", e);
            }
            throw e;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void restrict(Path path) {
        try {
            AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (acl != null) {
                acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
            } else {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort: not every file system has permissions.
        }
    }

    private HttpResponse<String> get(URI uri) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(URI uri, Map<String, String> fields) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(fields)))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static UnavailableException unreachable(IOException e) {
        String cause = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        return new UnavailableException("Couldn't reach ChatGPT sign-in: " + cause, true);
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> query = new HashMap<>();
        for (String pair : raw == null ? new String[0] : raw.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                // The server has already rejected malformed escapes, so decoding can't throw.
                query.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return query;
    }

    private static void page(HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = ("<!doctype html><meta charset=\"utf-8\"><title>Builder</title><p>" + text + "</p>")
                .getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Connection", "close");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static JsonObject object(String json) throws BuildException {
        try {
            return JsonParser.parseString(json).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new BuildException("OpenAI's sign-in service sent back something unexpected. Try again.");
        }
    }

    private static String string(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    /** The error shape isn't documented: accept {"error":"code"} and {"error":{"code":"code"}}. */
    private static String errorCode(String body) {
        try {
            JsonElement error = JsonParser.parseString(body).getAsJsonObject().get("error");
            return safe(error.isJsonObject() ? string(error.getAsJsonObject(), "code") : error.getAsString());
        } catch (RuntimeException e) {
            return "no error code";
        }
    }

    private static String safe(String code) {
        return code != null && code.matches("[A-Za-z0-9_.-]{1,64}") ? code : "no error code";
    }

    private static long expiry(JsonObject tokens) {
        return Instant.now().getEpochSecond() + (tokens.has("expires_in") ? tokens.get("expires_in").getAsLong() : 3600);
    }

    private String secret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String decode(String base64) {
        return new String(Base64.getUrlDecoder().decode(base64), StandardCharsets.UTF_8);
    }
}
