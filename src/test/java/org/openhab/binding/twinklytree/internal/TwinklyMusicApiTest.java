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
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests Mood selection, power staging, and state readback for the Twinkly Music API.
 *
 * @author omatzyo - Initial contribution
 */
class TwinklyMusicApiTest {
    private static JsonObject json(String body) {
        return JsonParser.parseString(body).getAsJsonObject();
    }

    private static TwinklyHttpFixture fixture(AtomicReference<JsonObject> state) throws IOException {
        return new TwinklyHttpFixture(request -> {
            if (!request.path().equals("/xmusic/v1/music/mode")) {
                return new TwinklyHttpFixture.Reply(404, "Not found");
            }
            if ("POST".equals(request.method())) {
                JsonObject next = request.json();
                // A bare v2 command retains the dongle's existing selection.
                if (!next.has("config") && state.get().has("config")) {
                    next.add("config", state.get().get("config"));
                }
                next.addProperty("code", 1000);
                state.set(next);
                return new TwinklyHttpFixture.Reply(200, "{\"code\":1000}");
            }
            return new TwinklyHttpFixture.Reply(200, state.get().toString());
        });
    }

    @Test
    void selectingAMoodWhileOffDoesNotSendAnyPowerOrConfigurationWrite() throws Exception {
        var state = new AtomicReference<>(json("{\"code\":1000,\"mode\":\"off\"}"));
        try (var fixture = fixture(state)) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            var actual = music.selectMood(1);
            assertEquals("off", actual.mode());
            assertNull(actual.mood());
            assertNull(actual.effect());
            assertTrue(fixture.calls("/music/mode").stream().allMatch(call -> "GET".equals(call.method())));
        }
    }

    @Test
    void explicitOnAppliesStagedMoodInShuffleModeAndReadsBackActualState() throws Exception {
        var state = new AtomicReference<>(json("{\"code\":1000,\"mode\":\"off\"}"));
        try (var fixture = fixture(state)) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            music.selectMood(1);
            var actual = music.setPower(true);
            assertEquals("v2", actual.mode());
            assertEquals(1, actual.mood());
            assertEquals(-1, actual.effect());
            var writes = fixture.calls("/music/mode").stream().filter(call -> "POST".equals(call.method())).toList();
            assertEquals(1, writes.size());
            assertEquals(json("{\"mode\":\"v2\",\"config\":{\"mood_index\":1,\"effect_index\":-1}}"),
                    writes.getFirst().json());
            assertEquals("GET", fixture.calls("/music/mode").getLast().method());
        }
    }

    @Test
    void changingAnActiveMoodResetsTheOldEffectSlotToShuffle() throws Exception {
        var state = new AtomicReference<>(
                json("{\"code\":1000,\"mode\":\"v2\",\"config\":{\"mood_index\":1,\"effect_index\":7}}"));
        try (var fixture = fixture(state)) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            var actual = music.selectMood(2);
            assertEquals(2, actual.mood());
            assertEquals(-1, actual.effect());
            assertEquals(3, fixture.calls("/music/mode").size());
        }
    }

    @Test
    void explicitOnWithoutAStagedMoodDoesNotGuessOrOverwriteTheExistingSelection() throws Exception {
        var state = new AtomicReference<>(
                json("{\"code\":1000,\"mode\":\"off\",\"config\":{\"mood_index\":4,\"effect_index\":3}}"));
        try (var fixture = fixture(state)) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            var actual = music.setPower(true);
            assertEquals(4, actual.mood());
            assertEquals(3, actual.effect());
            assertEquals(json("{\"mode\":\"v2\"}"), fixture.calls("/music/mode").getFirst().json());
        }
    }

    @Test
    void offWritesOnlyOffAndPreservesStagedSelectionForNextExplicitOn() throws Exception {
        var state = new AtomicReference<>(json("{\"code\":1000,\"mode\":\"off\"}"));
        try (var fixture = fixture(state)) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            music.selectMood(5);
            music.setPower(false);
            var writes = fixture.calls("/music/mode").stream().filter(call -> "POST".equals(call.method())).toList();
            assertEquals(json("{\"mode\":\"off\"}"), writes.getFirst().json());
            assertEquals(5, music.setPower(true).mood());
        }
    }

    @Test
    void unknownOrLegacyModesAreReportedAndNeverSilentlyRewrittenByMoodSelection() throws Exception {
        var state = new AtomicReference<>(json("{\"code\":1000,\"mode\":\"v1\"}"));
        try (var fixture = fixture(state)) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            assertEquals("v1", music.selectMood(1).mode());
            assertTrue(fixture.calls("/music/mode").stream().allMatch(call -> "GET".equals(call.method())));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 6, Integer.MAX_VALUE, Integer.MIN_VALUE })
    void rejectsInvalidMoodBeforeContactingTheDevice(int mood) throws Exception {
        var state = new AtomicReference<>(json("{\"code\":1000,\"mode\":\"off\"}"));
        try (var fixture = fixture(state)) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            assertThrows(IllegalArgumentException.class, () -> music.selectMood(mood));
            assertTrue(fixture.requests.isEmpty());
        }
    }

    @Test
    void aSuccessfulPostDoesNotPretendTheRequestedModeWasObserved() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200,
                "POST".equals(request.method()) ? "{\"code\":1000}" : "{\"code\":1000,\"mode\":\"off\"}"))) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            assertEquals("off", music.setPower(true).mode());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"code\":1000,\"mode\":\"v2\",\"config\":{\"mood_index\":1.5}}",
            "{\"code\":1000,\"mode\":\"v2\",\"config\":{\"effect_index\":\"1\"}}",
            "{\"code\":1000,\"mode\":\"v2\",\"config\":\"invalid\"}", "{\"code\":1000,\"mode\":\"\"}" })
    void rejectsMalformedStateInsteadOfPublishingInventedValues(String response) throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> new TwinklyHttpFixture.Reply(200, response))) {
            var music = new TwinklyMusicApi(new TwinklyApiClient(fixture.base("xmusic"), 500));
            assertThrows(IOException.class, music::readState);
        }
    }
}
