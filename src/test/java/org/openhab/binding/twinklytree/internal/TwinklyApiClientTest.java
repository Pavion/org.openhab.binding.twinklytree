/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.twinklytree.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests authentication, validation, and bounded transport behavior of the Twinkly API client.
 *
 * @author omatzyo - Initial contribution
 */
class TwinklyApiClientTest {
    private static final String SUCCESS = "{\"code\":1000,\"mode\":\"off\"}";

    @Test
    void authenticatesWithRandom32ByteChallengeAndVerifiedToken() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, SUCCESS))) {
            var client = new TwinklyApiClient(fixture.base("xled"), 500);
            assertEquals("off", client.get("led/mode").get("mode").getAsString());
            client.get("led/mode");
            assertEquals(1, fixture.logins.get());
            var login = fixture.calls("/login").getFirst();
            assertNull(login.token());
            assertEquals(32, Base64.getDecoder().decode(login.json().get("challenge").getAsString()).length);
            var verify = fixture.calls("/verify").getFirst();
            assertEquals("token-1", verify.token());
            assertEquals("challenge", verify.json().get("challenge-response").getAsString());
            assertEquals("token-1", fixture.calls("/led/mode").getFirst().token());
        }
    }

    @Test
    void noContentIsOnlyAcceptedForReadingTheXledCurrentMovie() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(204, ""))) {
            var light = new TwinklyApiClient(fixture.base("xled"), 500);
            var music = new TwinklyApiClient(fixture.base("xmusic"), 500);
            assertEquals(-1, TwinklyApiClient.requiredInt(light.get("movies/current"), "id"));
            assertThrows(IOException.class, () -> light.post("movies/current", new JsonObject()));
            assertThrows(IOException.class, () -> light.get("led/mode"));
            assertThrows(IOException.class, () -> music.get("movies/current"));
            assertEquals(2, fixture.logins.get());
            assertEquals(1, fixture.calls("xled/v1/movies/current").stream()
                    .filter(request -> "POST".equals(request.method())).count());
        }
    }

    @Test
    void movieReadStillRejectsEmpty200AndHttpError() throws Exception {
        AtomicInteger response = new AtomicInteger(200);
        try (var fixture = new TwinklyHttpFixture(
                request -> new TwinklyHttpFixture.Reply(response.get(), ""))) {
            var light = new TwinklyApiClient(fixture.base("xled"), 500);
            assertThrows(IOException.class, () -> light.get("movies/current"));
            response.set(503);
            assertThrows(TwinklyApiException.class, () -> light.get("movies/current"));
            assertEquals(1, fixture.logins.get());
        }
    }

    @Test
    void sendsJsonAndUsesSeparateMusicApiRoot() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, SUCCESS))) {
            var client = new TwinklyApiClient(fixture.base("xmusic"), 500);
            var payload = new JsonObject();
            payload.addProperty("mode", "off");
            client.post("music/mode", payload);
            var call = fixture.calls("/music/mode").getFirst();
            assertEquals("POST", call.method());
            assertEquals("/xmusic/v1/music/mode", call.path());
            assertTrue(call.contentType().startsWith("application/json"));
            assertEquals(payload, call.json());
        }
    }

    @Test
    void retriesOnlyOnceAfterAnExplicit401() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (var fixture = new TwinklyHttpFixture(
                request -> calls.incrementAndGet() == 1 ? new TwinklyHttpFixture.Reply(401, "Invalid Token.")
                        : new TwinklyHttpFixture.Reply(200, SUCCESS))) {
            var client = new TwinklyApiClient(fixture.base("xled"), 500);
            client.get("led/mode");
            assertEquals(2, calls.get());
            assertEquals(2, fixture.logins.get());
            assertEquals("token-2", fixture.calls("/led/mode").getLast().token());
        }
    }

    @Test
    void stopsAfterASecond401() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(401, "Invalid Token."))) {
            var client = new TwinklyApiClient(fixture.base("xled"), 500);
            assertThrows(TwinklyApiException.class, () -> client.get("led/mode"));
            assertEquals(2, fixture.logins.get());
            assertEquals(2, fixture.calls("/led/mode").size());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 302, 403, 404, 429, 500, 503 })
    void neverReplaysAPostAfterOtherHttpFailures(int status) throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(status, "not JSON"))) {
            var client = new TwinklyApiClient(fixture.base("xled"), 500);
            assertThrows(TwinklyApiException.class, () -> client.post("music/enabled", new JsonObject()));
            assertEquals(1, fixture.logins.get());
            assertEquals(1, fixture.calls("/music/enabled").size());
        }
    }

    @Test
    void invalidArgument1101IsNotAnAuthenticationFailure() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, "{\"code\":1101}"))) {
            var client = new TwinklyApiClient(fixture.base("xmusic"), 500);
            var error = assertThrows(TwinklyApiException.class, () -> client.post("music/mode", new JsonObject()));
            assertTrue(error.isApplicationError());
            assertFalse(error.isUnauthorized());
            assertEquals(1, fixture.logins.get());
            assertEquals(1, fixture.calls("/music/mode").size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "not json", "[]", "null", "{}", "{\"code\":1000.5}", "{\"code\":\"1000\"}",
            "{\"code\":null}" })
    void rejectsMissingMalformedAndNonObjectResponses(String body) throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, body))) {
            var client = new TwinklyApiClient(fixture.base("xled"), 500);
            assertThrows(IOException.class, () -> client.get("led/mode"));
            assertEquals(1, fixture.calls("/led/mode").size());
        }
    }

    @Test
    void timeoutIsBoundedAndDoesNotReplayACommand() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, SUCCESS, 400))) {
            var client = new TwinklyApiClient(fixture.base("xmusic"), 100);
            long started = System.nanoTime();
            assertThrows(SocketTimeoutException.class, () -> client.post("music/mode", new JsonObject()));
            assertTrue((System.nanoTime() - started) / 1_000_000 < 1500);
            assertEquals(1, fixture.calls("/music/mode").size());
            assertEquals(1, fixture.logins.get());
        }
    }

    @Test
    void failedVerificationDoesNotCacheAnUnverifiedToken() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, SUCCESS))) {
            var client = new TwinklyApiClient(fixture.base("xled"), 500);
            fixture.verifyReply = new TwinklyHttpFixture.Reply(200, "{\"code\":1101}");
            assertThrows(IOException.class, () -> client.get("led/mode"));
            assertEquals(0, fixture.calls("/led/mode").size());
            fixture.verifyReply = new TwinklyHttpFixture.Reply(200, "{\"code\":1000}");
            client.get("led/mode");
            assertEquals(2, fixture.logins.get());
            assertEquals("token-2", fixture.calls("/led/mode").getFirst().token());
        }
    }

    @Test
    void refreshesExpiredTokensBeforeSendingACommand() throws Exception {
        MutableClock clock = new MutableClock();
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, SUCCESS))) {
            var client = new TwinklyApiClient(fixture.base("xled"), 500, clock);
            client.get("led/mode");
            clock.millis += 3_600_001;
            client.get("led/mode");
            assertEquals(2, fixture.logins.get());
            assertEquals(2, fixture.calls("/led/mode").size());
        }
    }

    @Test
    void boundsResponseSize() throws Exception {
        String oversized = "{\"code\":1000,\"data\":\"" + "x".repeat(1024 * 1024) + "\"}";
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, oversized))) {
            var client = new TwinklyApiClient(fixture.base("xled"), 500);
            assertThrows(IOException.class, () -> client.get("summary"));
        }
    }

    @Test
    void strictlyValidatesNumericFlagsWithoutTruncatingFractions() throws Exception {
        var flags = JsonParser.parseString("{\"on\":1,\"off\":false,\"bad\":1.5,\"text\":\"1\",\"two\":2}")
                .getAsJsonObject();
        assertTrue(TwinklyApiClient.requiredFlag(flags, "on"));
        assertFalse(TwinklyApiClient.requiredFlag(flags, "off"));
        assertThrows(IOException.class, () -> TwinklyApiClient.requiredFlag(flags, "bad"));
        assertThrows(IOException.class, () -> TwinklyApiClient.requiredFlag(flags, "text"));
        assertThrows(IOException.class, () -> TwinklyApiClient.requiredFlag(flags, "two"));
        assertThrows(IOException.class, () -> TwinklyApiClient.requiredFlag(flags, "missing"));
    }

    private static class MutableClock extends Clock {
        long millis = 0;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public long millis() {
            return millis;
        }
    }
}
