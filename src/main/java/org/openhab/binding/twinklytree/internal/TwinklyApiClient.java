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
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Bounded, authenticated transport shared by the xled and xmusic APIs.
 * Only an explicit HTTP 401 permits a request to be repeated after authentication.
 */
@NonNullByDefault
public class TwinklyApiClient {
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final URI baseURI;
    private final int timeoutMillis;
    private final Clock clock;
    private @Nullable String token;
    private long tokenExpiresAt;
    private volatile boolean closed;

    public TwinklyApiClient(URL baseURL, int timeoutMillis) {
        this(baseURL, timeoutMillis, Clock.systemUTC());
    }

    TwinklyApiClient(URL baseURL, int timeoutMillis, Clock clock) {
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("HTTP timeout must be positive");
        }
        this.baseURI = URI.create(baseURL.toExternalForm());
        this.timeoutMillis = timeoutMillis;
        this.clock = clock;
    }

    public JsonObject get(String path) throws IOException {
        return request("GET", path, null);
    }

    public JsonObject post(String path, JsonObject payload) throws IOException {
        return request("POST", path, payload);
    }

    private JsonObject request(String method, String path, @Nullable JsonObject payload) throws IOException {
        String used = verifiedToken(null);
        try {
            return exchange(method, path, payload, used);
        } catch (TwinklyApiException e) {
            if (!e.isUnauthorized()) {
                throw e;
            }
            return exchange(method, path, payload, verifiedToken(used));
        }
    }

    // Only login/verify must be serialized. A slow poll must not monopolize an authenticated connection.
    private synchronized String verifiedToken(@Nullable String rejected) throws IOException {
        String known = token;
        if (known != null && !known.equals(rejected) && clock.millis() < tokenExpiresAt) {
            return known;
        }
        token = null;
        byte[] challenge = new byte[32];
        RANDOM.nextBytes(challenge);
        JsonObject login = new JsonObject();
        login.addProperty("challenge", Base64.getEncoder().encodeToString(challenge));
        JsonObject response = exchange("POST", "login", login, null);
        String unverifiedToken = requiredString(response, "authentication_token");
        String challengeResponse = requiredString(response, "challenge-response");
        int expiresIn = requiredInt(response, "authentication_token_expires_in");
        if (expiresIn <= 0) {
            throw new IOException("Twinkly returned an invalid token lifetime");
        }
        JsonObject verify = new JsonObject();
        verify.addProperty("challenge-response", challengeResponse);
        exchange("POST", "verify", verify, unverifiedToken);
        tokenExpiresAt = clock.millis() + (long) expiresIn * 1000;
        token = unverifiedToken;
        return unverifiedToken;
    }

    void close() {
        closed = true;
    }

    private JsonObject exchange(String method, String path, @Nullable JsonObject payload, @Nullable String authToken)
            throws IOException {
        if (closed) {
            throw new IOException("Twinkly client closed");
        }
        if (path.startsWith("/") || path.contains(":") || path.contains("..")) {
            throw new IllegalArgumentException("API paths must be relative to the configured API root");
        }
        HttpURLConnection connection = (HttpURLConnection) baseURI.resolve(path).toURL().openConnection();
        connection.setConnectTimeout(timeoutMillis);
        connection.setReadTimeout(timeoutMillis);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", "application/json");
        if (authToken != null) {
            connection.setRequestProperty("X-Auth-Token", authToken);
        }
        try {
            if (payload != null) {
                byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.setDoOutput(true);
                try (OutputStream stream = connection.getOutputStream()) {
                    stream.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new TwinklyApiException(path, status, 0);
            }
            // Some joined xled controllers have no local movie. Preserve the numeric readback
            // convention (-1 = no current movie); never interpret an empty command response as success.
            if (status == HttpURLConnection.HTTP_NO_CONTENT && "GET".equals(method)
                    && "movies/current".equals(path) && "/xled/v1/movies/current".equals(connection.getURL().getPath())) {
                JsonObject noMovie = new JsonObject();
                noMovie.addProperty("code", 1000);
                noMovie.addProperty("id", -1);
                return noMovie;
            }
            byte[] bytes;
            try (InputStream stream = connection.getInputStream()) {
                bytes = stream.readNBytes(MAX_RESPONSE_BYTES + 1);
            }
            if (bytes.length > MAX_RESPONSE_BYTES) {
                throw new IOException("Twinkly response exceeds maximum size for " + path);
            }
            try {
                JsonElement parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) {
                    throw new IOException("Twinkly returned a non-object JSON response for " + path);
                }
                JsonObject result = parsed.getAsJsonObject();
                int code = requiredInt(result, "code");
                if (code != 1000) {
                    throw new TwinklyApiException(path, status, code);
                }
                return result;
            } catch (JsonParseException | IllegalStateException e) {
                throw new IOException("Twinkly returned invalid JSON for " + path, e);
            }
        } finally {
            connection.disconnect();
        }
    }

    public static String requiredString(JsonObject json, String key) throws IOException {
        JsonElement value = json.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isEmpty()) {
            throw new IOException("Twinkly response is missing a valid " + key);
        }
        return value.getAsString();
    }

    public static int requiredInt(JsonObject json, String key) throws IOException {
        JsonElement value = json.get(key);
        try {
            if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                return value.getAsBigDecimal().intValueExact();
            }
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IOException("Twinkly response contains an invalid " + key, e);
        }
        throw new IOException("Twinkly response is missing a valid " + key);
    }

    public static boolean requiredFlag(JsonObject json, String key) throws IOException {
        JsonElement value = json.get(key);
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
            return value.getAsBoolean();
        }
        int flag = requiredInt(json, key);
        if (flag != 0 && flag != 1) {
            throw new IOException("Twinkly response contains an invalid " + key);
        }
        return flag == 1;
    }
}
