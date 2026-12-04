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

import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** The Music dongle's v2 Moods API; selecting a mood while off never powers it on. */
@NonNullByDefault
public class TwinklyMusicApi {
    private final TwinklyApiClient client;
    private @Nullable Integer stagedMood;
    private @Nullable Integer stagedEffect;

    public record State(String mode, @Nullable Integer mood, @Nullable Integer effect) {
    }

    public TwinklyMusicApi(TwinklyApiClient client) {
        this.client = client;
    }

    public synchronized State readState() throws IOException {
        JsonObject result = client.get("music/mode");
        String mode = TwinklyApiClient.requiredString(result, "mode");
        Integer mood = null;
        Integer effect = null;
        JsonElement config = result.get("config");
        if (config != null && !config.isJsonNull() && !config.isJsonObject()) {
            throw new IOException("Twinkly Music returned an invalid configuration object");
        }
        if (config != null && config.isJsonObject()) {
            JsonObject values = config.getAsJsonObject();
            if (values.has("mood_index") && !values.get("mood_index").isJsonNull()) {
                mood = TwinklyApiClient.requiredInt(values, "mood_index");
            }
            if (values.has("effect_index") && !values.get("effect_index").isJsonNull()) {
                effect = TwinklyApiClient.requiredInt(values, "effect_index");
            }
        }
        return new State(mode, mood, effect);
    }

    public synchronized State setPower(boolean on) throws IOException {
        JsonObject payload = new JsonObject();
        payload.addProperty("mode", on ? "v2" : "off");
        Integer mood = stagedMood;
        Integer effect = stagedEffect;
        if (on && mood != null && effect != null) {
            payload.add("config", config(mood, effect));
        }
        client.post("music/mode", payload);
        if (on) {
            stagedMood = null;
            stagedEffect = null;
        }
        return readState();
    }

    public synchronized State selectMood(int mood) throws IOException {
        validateMood(mood);
        State actual = readState();
        return select(actual, mood, -1);
    }

    private State select(State actual, int mood, int effect) throws IOException {
        if (!"v2".equals(actual.mode())) {
            // OFF and legacy/unknown modes are preserved until an explicit power ON command.
            stagedMood = mood;
            stagedEffect = effect;
            return actual;
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("mode", "v2");
        payload.add("config", config(mood, effect));
        client.post("music/mode", payload);
        stagedMood = null;
        stagedEffect = null;
        return readState();
    }

    private static JsonObject config(int mood, int effect) {
        JsonObject result = new JsonObject();
        result.addProperty("mood_index", mood);
        result.addProperty("effect_index", effect);
        return result;
    }

    private static void validateMood(int mood) {
        if (mood < 0 || mood > 5) {
            throw new IllegalArgumentException("Music mood index must be between 0 and 5");
        }
    }

}
