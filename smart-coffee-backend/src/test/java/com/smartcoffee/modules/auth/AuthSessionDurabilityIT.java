package com.smartcoffee.modules.auth;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcoffee.modules.auth.security.RefreshTokenService;
import com.smartcoffee.testsupport.IntegrationTestBase;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuthSessionDurabilityIT extends IntegrationTestBase {
    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RefreshTokenService refreshTokens;

    private final RestTemplate rest = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper();

    private record HttpResult(int status, String body, HttpHeaders headers) {}

    private record Account(UUID userId, String accessToken, String cookie, String setCookie) {}

    @Test
    void failedLoginCountIsCommittedBeforeUnauthorizedResponse() {
        Account account = register();

        HttpResult response = login(account, "Wrong!Pass123");

        assertEquals(401, response.status());
        assertEquals(1, failedLoginCount(account.userId()));
    }

    @Test
    void fifthFailurePersistsLockAndCorrectPasswordIsRejected() {
        Account account = register();

        for (int attempt = 0; attempt < 5; attempt++) {
            assertEquals(401, login(account, "Wrong!Pass123").status());
        }

        assertEquals(5, failedLoginCount(account.userId()));
        assertEquals(
                Boolean.TRUE,
                jdbc.queryForObject(
                        "select locked_until > now() from identity.user_credentials "
                                + "where user_id = ?::uuid",
                        Boolean.class,
                        account.userId().toString()));
        assertEquals(401, login(account, "Str0ng!Pass").status());
        assertEquals(5, failedLoginCount(account.userId()));
    }

    @Test
    void expiredLockAllowsCorrectPasswordAndResetsFailureCount() {
        Account account = register();
        jdbc.update(
                "update identity.user_credentials set failed_login_count = 5, "
                        + "locked_until = now() - interval '1 second' where user_id = ?::uuid",
                account.userId().toString());

        assertEquals(200, login(account, "Str0ng!Pass").status());
        assertEquals(0, failedLoginCount(account.userId()));
        assertEquals(
                Boolean.TRUE,
                jdbc.queryForObject(
                        "select locked_until is null from identity.user_credentials "
                                + "where user_id = ?::uuid",
                        Boolean.class,
                        account.userId().toString()));
    }

    @Test
    void refreshReuseDurablyRevokesFamilyAndClearsCookie() {
        Account account = register();
        UUID familyId = familyId(account.cookie());
        HttpResult rotation = refresh(account.cookie());
        assertEquals(200, rotation.status());
        assertNotEquals(account.cookie(), cookiePair(rotation));

        HttpResult reuse = refresh(account.cookie());

        assertEquals(401, reuse.status());
        assertEquals(0, activeSessions(familyId));
        assertCookieCleared(reuse, account.setCookie());
        assertFalse(reuse.body().contains(cookieValue(account.cookie())));
    }

    @Test
    void disabledUserCannotRefreshAndRejectedCookieIsCleared() {
        Account account = register();
        jdbc.update(
                "update identity.users set status = 'DISABLED' where user_id = ?::uuid",
                account.userId().toString());

        HttpResult response = refresh(account.cookie());

        assertEquals(401, response.status());
        assertCookieCleared(response, account.setCookie());
        assertFalse(response.body().contains("accessToken"));
    }

    @Test
    void lockedUserCannotRefresh() {
        Account statusLocked = register();
        jdbc.update(
                "update identity.users set status = 'LOCKED' where user_id = ?::uuid",
                statusLocked.userId().toString());

        HttpResult statusResponse = refresh(statusLocked.cookie());
        assertEquals(401, statusResponse.status());
        assertCookieCleared(statusResponse, statusLocked.setCookie());

        Account credentialLocked = register();
        jdbc.update(
                "update identity.user_credentials set locked_until = now() + interval '15 minutes' "
                        + "where user_id = ?::uuid",
                credentialLocked.userId().toString());

        HttpResult credentialResponse = refresh(credentialLocked.cookie());
        assertEquals(401, credentialResponse.status());
        assertCookieCleared(credentialResponse, credentialLocked.setCookie());
    }

    @Test
    void concurrentRefreshHasAtMostOneSuccessAndNoDuplicateActiveDescendants()
            throws Exception {
        Account account = register();
        UUID familyId = familyId(account.cookie());
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<HttpResult> first = executor.submit(
                    () -> refreshAfterBarrier(account.cookie(), ready, start));
            Future<HttpResult> second = executor.submit(
                    () -> refreshAfterBarrier(account.cookie(), ready, start));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            HttpResult firstResponse = first.get(30, TimeUnit.SECONDS);
            HttpResult secondResponse = second.get(30, TimeUnit.SECONDS);
            int successes =
                    (firstResponse.status() == 200 ? 1 : 0)
                            + (secondResponse.status() == 200 ? 1 : 0);

            assertTrue(successes <= 1);
            assertTrue(activeSessions(familyId) <= 1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void logoutRevokesSessionAndClearsCookie() {
        Account account = register();
        UUID familyId = familyId(account.cookie());

        HttpResult response =
                send(HttpMethod.POST, "/api/v1/auth/logout", null, account.cookie(), null);

        assertEquals(204, response.status());
        assertCookieCleared(response, account.setCookie());
        assertEquals(0, activeSessions(familyId));
    }

    @Test
    void logoutAllInvalidatesAccessTokenAndClearsCookie() {
        Account account = register();

        HttpResult response =
                send(
                        HttpMethod.POST,
                        "/api/v1/auth/logout-all",
                        null,
                        account.cookie(),
                        account.accessToken());

        assertEquals(204, response.status());
        assertCookieCleared(response, account.setCookie());
        assertEquals(
                401,
                send(
                                HttpMethod.GET,
                                "/api/v1/users/me",
                                null,
                                null,
                                account.accessToken())
                        .status());
    }

    @Test
    void refreshReuseDoesNotAffectAnotherUsersSession() {
        Account affected = register();
        Account unaffected = register();
        refresh(affected.cookie());

        HttpResult rejected = refresh(affected.cookie());
        assertEquals(401, rejected.status());

        assertEquals(200, refresh(unaffected.cookie()).status());
        assertEquals(
                200,
                send(
                                HttpMethod.GET,
                                "/api/v1/users/me",
                                null,
                                null,
                                unaffected.accessToken())
                        .status());
    }

    private HttpResult refreshAfterBarrier(
            String cookie, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Refresh start barrier timed out.");
        }
        return refresh(cookie);
    }

    private Account register() {
        String email = "m1r-" + UUID.randomUUID() + "@smart.coffee";
        HttpResult response =
                send(
                        HttpMethod.POST,
                        "/api/v1/auth/register",
                        json(
                                Map.of(
                                        "fullName",
                                        "M1 Recovery",
                                        "email",
                                        email,
                                        "password",
                                        "Str0ng!Pass",
                                        "preferredLanguage",
                                        "en-US")),
                        null,
                        null);
        assertEquals(201, response.status(), response.body());
        JsonNode data = readJson(response.body()).path("data");
        return new Account(
                UUID.fromString(data.path("userId").asText()),
                data.path("accessToken").asText(),
                cookiePair(response),
                response.headers().getFirst(HttpHeaders.SET_COOKIE));
    }

    private HttpResult login(Account account, String password) {
        String email =
                jdbc.queryForObject(
                        "select email from identity.users where user_id = ?::uuid",
                        String.class,
                        account.userId().toString());
        return send(
                HttpMethod.POST,
                "/api/v1/auth/login",
                json(Map.of("email", email, "password", password)),
                null,
                null);
    }

    private HttpResult refresh(String cookie) {
        return send(HttpMethod.POST, "/api/v1/auth/refresh", null, cookie, null);
    }

    private HttpResult send(
            HttpMethod method, String path, String body, String cookie, String bearer) {
        HttpHeaders headers = new HttpHeaders();
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        if (cookie != null) {
            headers.set(HttpHeaders.COOKIE, cookie);
        }
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        try {
            ResponseEntity<String> response =
                    rest.exchange(
                            "http://localhost:" + port + path,
                            method,
                            new HttpEntity<>(body, headers),
                            String.class);
            return new HttpResult(
                    response.getStatusCode().value(),
                    response.getBody(),
                    response.getHeaders());
        } catch (RestClientResponseException exception) {
            HttpHeaders responseHeaders = exception.getResponseHeaders();
            return new HttpResult(
                    exception.getStatusCode().value(),
                    exception.getResponseBodyAsString(),
                    responseHeaders == null ? new HttpHeaders() : responseHeaders);
        }
    }

    private int failedLoginCount(UUID userId) {
        return jdbc.queryForObject(
                "select failed_login_count from identity.user_credentials where user_id = ?::uuid",
                Integer.class,
                userId.toString());
    }

    private UUID familyId(String cookie) {
        return jdbc.queryForObject(
                "select token_family_id from identity.auth_sessions where refresh_token_hash = ?",
                UUID.class,
                refreshTokens.hash(cookieValue(cookie)));
    }

    private int activeSessions(UUID familyId) {
        return jdbc.queryForObject(
                "select count(*) from identity.auth_sessions "
                        + "where token_family_id = ?::uuid and revoked_at is null",
                Integer.class,
                familyId.toString());
    }

    private static String cookiePair(HttpResult response) {
        String setCookie = response.headers().getFirst(HttpHeaders.SET_COOKIE);
        assertNotNull(setCookie, "Expected a Set-Cookie response header.");
        return setCookie.split(";", 2)[0];
    }

    private static String cookieValue(String cookiePair) {
        return cookiePair.substring(cookiePair.indexOf('=') + 1);
    }

    private static void assertCookieCleared(HttpResult response, String originalSetCookie) {
        String cleared = response.headers().getFirst(HttpHeaders.SET_COOKIE);
        assertNotNull(cleared, "Rejected/logout response must clear the refresh cookie.");
        assertTrue(cleared.startsWith("refresh_token="));
        assertEquals("", cookieValue(cleared.split(";", 2)[0]));
        assertEquals(attribute(originalSetCookie, "path"), attribute(cleared, "path"));
        assertEquals(attribute(originalSetCookie, "samesite"), attribute(cleared, "samesite"));
        assertEquals(hasFlag(originalSetCookie, "secure"), hasFlag(cleared, "secure"));
        assertTrue(hasFlag(cleared, "httponly"));
        assertEquals("0", attribute(cleared, "max-age"));
    }

    private static boolean hasFlag(String cookie, String name) {
        for (String part : cookie.split(";")) {
            if (part.trim().equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static String attribute(String cookie, String name) {
        String prefix = name.toLowerCase(Locale.ROOT) + "=";
        for (String part : cookie.split(";")) {
            String value = part.trim();
            if (value.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                return value.substring(value.indexOf('=') + 1);
            }
        }
        return null;
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not encode test request.", exception);
        }
    }

    private JsonNode readJson(String value) {
        try {
            return mapper.readTree(value);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not decode test response.", exception);
        }
    }
}
