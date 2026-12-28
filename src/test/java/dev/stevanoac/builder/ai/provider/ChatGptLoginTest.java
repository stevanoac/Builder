package dev.stevanoac.builder.ai.provider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.UnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(10)
class ChatGptLoginTest {

    private static final String PLAN = "openid email offline_access chatgpt.tokens.use.direct";

    private static KeyPair keys;

    @TempDir
    Path folder;

    private final HttpClient browser = HttpClient.newHttpClient();
    private final AtomicInteger refreshes = new AtomicInteger();
    private HttpServer server;
    private URI issuer;
    private ChatGptLogin login;

    // What the fake issuer answers with.
    private String nonce;
    private String challenge;
    private String scope = PLAN;
    private long expiresIn = 3600;
    private boolean badSignature;
    private int refreshStatus = 200;
    private String refreshError = "";

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
    }

    @BeforeEach
    void startIssuer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            Map<String, String> form = query(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int status = 200;
            String body = "";
            try {
                if (path.endsWith("jwks.json")) {
                    RSAPublicKey key = (RSAPublicKey) keys.getPublic();
                    body = "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"k1\",\"n\":\"" + base64(key.getModulus())
                            + "\",\"e\":\"" + base64(key.getPublicExponent()) + "\"}]}";
                } else if (path.endsWith("openid-configuration")) {
                    body = "{\"revocation_endpoint\":\"" + issuer + "/revoke\"}";
                } else if (path.equals("/revoke")) {
                    assertEquals("refresh-1", form.get("token"));
                } else if (form.get("grant_type").equals("authorization_code")) {
                    assertEquals(challenge, base64(MessageDigest.getInstance("SHA-256")
                            .digest(form.get("code_verifier").getBytes(StandardCharsets.US_ASCII))));
                    body = "{\"access_token\":\"access-1\",\"refresh_token\":\"refresh-1\",\"id_token\":\"" + idToken()
                            + "\",\"expires_in\":" + expiresIn + ",\"scope\":\"" + scope + "\"}";
                } else {
                    int number = refreshes.incrementAndGet() + 1;
                    Thread.sleep(50);
                    status = refreshStatus;
                    body = status == 200
                            ? "{\"access_token\":\"access-" + number + "\",\"refresh_token\":\"refresh-" + number
                            + "\",\"expires_in\":3600,\"scope\":\"" + scope + "\"}"
                            : refreshError;
                }
            } catch (Exception | AssertionError e) {
                status = 418;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.setExecutor(Thread::startVirtualThread);
        server.start();
        login = new ChatGptLogin(file(), issuer);
    }

    @AfterEach
    void stop() {
        login.close();
        browser.shutdownNow();
        server.stop(0);
    }

    @Test
    void signsInAndSurvivesAReload() throws Exception {
        ChatGptLogin.Attempt attempt = login.start();
        Map<String, String> sent = query(attempt.url().getRawQuery());
        assertEquals("dynamic_agent_client", sent.get("client_id"));
        assertEquals("Builder for Minecraft", sent.get("agent_name_hint"));
        assertTrue(sent.get("ext_agent_host_id").startsWith("urn:uuid:"));
        assertNull(sent.get("prompt"));
        assertEquals(200, callback(attempt, "code=c&client_id=oaiapp_1"));
        assertEquals("steve@example.com", attempt.result().get());

        ChatGptLogin reloaded = new ChatGptLogin(file(), issuer);
        assertTrue(reloaded.signedIn());
        assertEquals("access-1", reloaded.accessToken());
        AclFileAttributeView acl = Files.getFileAttributeView(file(), AclFileAttributeView.class);
        if (acl != null) {
            assertEquals(List.of(acl.getOwner()), acl.getAcl().stream().map(e -> e.principal()).toList());
        }

        Map<String, String> again = query(reloaded.start().url().getRawQuery());
        assertEquals("oaiapp_1", again.get("client_id"));
        assertNull(again.get("agent_name_hint"));
        assertEquals(sent.get("ext_agent_host_id"), again.get("ext_agent_host_id"));
        reloaded.close();

        assertTrue(login.signOut());
        assertFalse(login.signedIn());
        assertEquals("oaiapp_1", saved().get("clientId").getAsString());
    }

    @Test
    void wrongStateDoesNotEndTheAttempt() throws Exception {
        ChatGptLogin.Attempt attempt = login.start();
        assertEquals(400, get(attempt, "code=c&client_id=oaiapp_1&state=wrong"));
        assertEquals(400, get(attempt, "error=access_denied"));
        assertFalse(attempt.result().isDone());
        assertEquals(200, callback(attempt, "code=c&client_id=oaiapp_1"));
        assertEquals("steve@example.com", attempt.result().get());
    }

    @Test
    void deniedFailsAndAsksForConsentNextTime() throws Exception {
        ChatGptLogin.Attempt attempt = login.start();
        callback(attempt, "error=access_denied");
        assertTrue(failure(attempt).contains("declined"));
        assertEquals("consent", query(login.start().url().getRawQuery()).get("prompt"));
    }

    @Test
    void newAttemptAndCloseFailThePendingOne() throws Exception {
        ChatGptLogin.Attempt first = login.start();
        ChatGptLogin.Attempt second = login.start();
        assertTrue(failure(first).contains("newer"));
        login.close();
        assertTrue(failure(second).contains("cancelled"));
    }

    @Test
    void rejectsABadNonce() throws Exception {
        ChatGptLogin.Attempt attempt = login.start();
        nonce = "someone-else";
        String state = query(attempt.url().getRawQuery()).get("state");
        challenge = query(attempt.url().getRawQuery()).get("code_challenge");
        get(attempt, "code=c&client_id=oaiapp_1&state=" + state);
        assertTrue(failure(attempt).contains("(nonce)"));
        assertFalse(login.signedIn());
    }

    @Test
    void rejectsABadSignature() throws Exception {
        badSignature = true;
        ChatGptLogin.Attempt attempt = login.start();
        callback(attempt, "code=c&client_id=oaiapp_1");
        assertTrue(failure(attempt).contains("(signature)"));
        assertFalse(login.signedIn());
    }

    @Test
    void requiresThePlanScope() throws Exception {
        scope = "openid email offline_access";
        ChatGptLogin.Attempt attempt = login.start();
        callback(attempt, "code=c&client_id=oaiapp_1");
        assertTrue(failure(attempt).contains("plan use wasn't allowed"));
        assertFalse(login.signedIn());
        assertThrows(BuildException.class, login::accessToken);
        assertEquals("consent", query(login.start().url().getRawQuery()).get("prompt"));
    }

    @Test
    void refreshRotatesAndSaves() throws Exception {
        signIn(10);
        assertEquals("access-2", login.accessToken());
        assertEquals("refresh-2", saved().get("refreshToken").getAsString());
        assertEquals("access-2", login.replace("access-1"));
        assertEquals("access-3", login.replace("access-2"));
        assertEquals(2, refreshes.get());
    }

    @Test
    void concurrentCallsRefreshOnce() throws Exception {
        signIn(10);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var calls = IntStream.range(0, 8).mapToObj(i -> pool.submit(login::accessToken)).toList();
            for (var call : calls) {
                assertEquals("access-2", call.get());
            }
        }
        assertEquals(1, refreshes.get());
    }

    @Test
    void terminalRefreshErrorClearsTokens() throws Exception {
        signIn(10);
        refreshStatus = 400;
        for (String error : List.of("{\"error\":\"invalid_grant\"}", "{\"error\":{\"code\":\"refresh_token_reused\"}}")) {
            refreshError = error;
            assertTrue(assertThrows(BuildException.class, login::accessToken).getMessage().contains("expired"));
            assertFalse(login.signedIn());
            assertFalse(saved().has("refreshToken"));
            assertEquals("oaiapp_1", saved().get("clientId").getAsString());
            assertTrue(saved().has("hostId"));
            signIn(10);
        }
    }

    @Test
    void outageKeepsTokens() throws Exception {
        signIn(10);
        refreshStatus = 503;
        assertTrue(assertThrows(UnavailableException.class, login::accessToken).retry);
        assertTrue(login.signedIn());
        assertEquals("refresh-1", saved().get("refreshToken").getAsString());
    }

    @Test
    void saysWhenTheFileBelongsToAnotherAccount() throws Exception {
        Files.writeString(file(), "{}");
        AclFileAttributeView folder = Files.getFileAttributeView(file().getParent(), AclFileAttributeView.class);
        assumeTrue(folder != null, "Only Windows locks files this way.");
        AclFileAttributeView locked = Files.getFileAttributeView(file(), AclFileAttributeView.class);
        List<AclEntry> before = folder.getAcl();
        EnumSet<AclEntryPermission> noDeleting = EnumSet.allOf(AclEntryPermission.class);
        noDeleting.remove(AclEntryPermission.DELETE_CHILD);
        folder.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(folder.getOwner())
                .setPermissions(noDeleting).build()));
        locked.setAcl(List.of());
        try {
            IOException e = assertThrows(IOException.class, () -> new ChatGptLogin(file()).start());
            assertTrue(e.getMessage().contains("belongs to another account"), e.toString());
        } finally {
            folder.setAcl(before);
            locked.setAcl(before);
        }
    }

    @Test
    void corruptFileMeansSignedOut() throws Exception {
        Files.writeString(file(), "{not json");
        assertFalse(new ChatGptLogin(file(), issuer).signedIn());
    }

    private Path file() {
        return folder.resolve("chatgpt.json");
    }

    private JsonObject saved() throws IOException {
        return JsonParser.parseString(Files.readString(file())).getAsJsonObject();
    }

    private void signIn(long seconds) throws Exception {
        expiresIn = seconds;
        ChatGptLogin.Attempt attempt = login.start();
        callback(attempt, "code=c&client_id=oaiapp_1");
        attempt.result().get();
    }

    private static String failure(ChatGptLogin.Attempt attempt) {
        ExecutionException e = assertThrows(ExecutionException.class, () -> attempt.result().get());
        return assertInstanceOf(BuildException.class, e.getCause()).getMessage();
    }

    /** What the browser does after the user approves: returns to the app with the attempt's state. */
    private int callback(ChatGptLogin.Attempt attempt, String parameters) throws Exception {
        Map<String, String> sent = query(attempt.url().getRawQuery());
        nonce = sent.get("nonce");
        challenge = sent.get("code_challenge");
        return get(attempt, parameters + "&state=" + sent.get("state"));
    }

    private int get(ChatGptLogin.Attempt attempt, String parameters) throws Exception {
        URI uri = URI.create(query(attempt.url().getRawQuery()).get("redirect_uri") + "?" + parameters);
        return browser.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private String idToken() throws Exception {
        long now = Instant.now().getEpochSecond();
        String head = text("{\"alg\":\"RS256\",\"kid\":\"k1\"}") + "." + text("{\"iss\":\"" + issuer
                + "\",\"aud\":\"oaiapp_1\",\"sub\":\"user-1\",\"email\":\"steve@example.com\",\"nonce\":\"" + nonce
                + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(keys.getPrivate());
        signature.update((badSignature ? "other" : head).getBytes(StandardCharsets.US_ASCII));
        return head + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
    }

    private static String text(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String base64(BigInteger number) {
        return base64(number.toByteArray());
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> query = new HashMap<>();
        for (String pair : raw.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                query.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return query;
    }
}
