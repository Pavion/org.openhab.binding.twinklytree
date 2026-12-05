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
import static org.openhab.binding.twinklytree.internal.TwinklyTreeBindingConstants.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Tests light handler commands, optional Music channels, and device state updates.
 *
 * @author omatzyo - Initial contribution
 */
class TwinklyTreeHandlerTest {
    private static Thing thing(String host) {
        ThingUID uid = new ThingUID(THING_TYPE_TWINKLY, "fixture");
        List<Channel> channels = List.of(ChannelBuilder.create(new ChannelUID(uid, CHANNEL_MODE), "String").build(),
                ChannelBuilder.create(new ChannelUID(uid, CHANNEL_SWITCH), "Switch").build(),
                ChannelBuilder.create(new ChannelUID(uid, CHANNEL_DIMMER), "Dimmer").build(),
                ChannelBuilder.create(new ChannelUID(uid, CHANNEL_CURRENT_MOVIE), "Number").build(),
                ChannelBuilder.create(new ChannelUID(uid, CHANNEL_MUSIC_ENABLED), "Switch").build(),
                ChannelBuilder.create(new ChannelUID(uid, CHANNEL_MUSIC_ACTIVE), "Switch").build());
        return ThingBuilder.create(THING_TYPE_TWINKLY, uid).withChannels(channels)
                .withConfiguration(new Configuration(Map.of("host", host, "refresh", BigDecimal.ZERO, "timeout",
                        BigDecimal.ONE, "enableMusicControl", true)))
                .build();
    }

    @Test
    void unsupportedOptionalMusicChannelsDoNotTakeTheLightOffline() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> request.path().endsWith("led/mode")
                ? new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"mode\":\"off\"}")
                : new TwinklyHttpFixture.Reply(404, "Not found"))) {
            Thing thing = thing(fixture.host());
            var capture = new Capture(Set.of(CHANNEL_MUSIC_ENABLED, CHANNEL_MUSIC_ACTIVE));
            var handler = new TwinklyTreeHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                capture.awaitOnline();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MUSIC_ENABLED), RefreshType.REFRESH);
                assertEquals(ThingStatus.ONLINE, capture.status.getStatus());
                assertEquals(UnDefType.UNDEF, capture.states.get(CHANNEL_MUSIC_ENABLED));
                assertEquals(UnDefType.UNDEF, capture.states.get(CHANNEL_MUSIC_ACTIVE));
                assertEquals(OnOffType.OFF, capture.states.get(CHANNEL_SWITCH));
                assertTrue(fixture.requests.stream().filter(request -> "POST".equals(request.method()))
                        .allMatch(request -> request.path().endsWith("login") || request.path().endsWith("verify")));
            } finally {
                handler.dispose();
            }
        }
    }

    @Test
    void participationUsesNumericEnableWithoutTurningOnLightsOrInventingAnActiveState() throws Exception {
        AtomicInteger enabled = new AtomicInteger();
        try (var fixture = new TwinklyHttpFixture(request -> {
            if (request.path().endsWith("led/mode")) {
                return new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"mode\":\"off\"}");
            }
            if ("POST".equals(request.method())) {
                enabled.set(request.json().get("enabled").getAsInt());
            }
            return new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"enabled\":" + enabled.get() + ",\"active\":0}");
        })) {
            Thing thing = thing(fixture.host());
            var capture = new Capture(Set.of());
            var handler = new TwinklyTreeHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                capture.awaitOnline();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MUSIC_ENABLED), OnOffType.ON);
                assertEquals(1, enabled.get());
                assertEquals(OnOffType.ON, capture.states.get(CHANNEL_MUSIC_ENABLED));
                assertEquals(OnOffType.OFF, capture.states.get(CHANNEL_MUSIC_ACTIVE));
                assertEquals(OnOffType.OFF, capture.states.get(CHANNEL_SWITCH));
                assertTrue(fixture.calls("led/mode").stream().allMatch(request -> "GET".equals(request.method())));
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MUSIC_ENABLED), OnOffType.OFF);
                assertEquals(0, enabled.get());
            } finally {
                handler.dispose();
            }
        }
    }

    @Test
    void brightnessZeroAndMovieZeroRemainValidAndNeitherImplicitlyTurnsOnTheLights() throws Exception {
        try (var fixture = new TwinklyHttpFixture(request -> {
            String response = request.path().endsWith("led/mode") ? "{\"code\":1000,\"mode\":\"off\"}"
                    : request.path().endsWith("led/out/brightness") ? "{\"code\":1000,\"value\":0}"
                            : "{\"code\":1000,\"id\":0}";
            return new TwinklyHttpFixture.Reply(200, response);
        })) {
            Thing thing = thing(fixture.host());
            var capture = new Capture(Set.of());
            var handler = new TwinklyTreeHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                capture.awaitOnline();
                int count = fixture.requests.size();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_DIMMER), OnOffType.ON);
                assertEquals(count, fixture.requests.size());
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_DIMMER), PercentType.ZERO);
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_CURRENT_MOVIE), new DecimalType(0));
                assertEquals(PercentType.ZERO, capture.states.get(CHANNEL_DIMMER));
                assertEquals(new DecimalType(0), capture.states.get(CHANNEL_CURRENT_MOVIE));
                assertTrue(fixture.calls("led/mode").stream().allMatch(request -> "GET".equals(request.method())));
                assertEquals(0, fixture.calls("movies/current").getFirst().json().get("id").getAsInt());
                assertEquals(0, fixture.calls("led/out/brightness").getFirst().json().get("value").getAsInt());
            } finally {
                handler.dispose();
            }
        }
    }

    @Test
    void musicCommandsRequireExplicitOptInWhileNormalLightControlsRemainAvailable() throws Exception {
        try (var fixture = new TwinklyHttpFixture(
                request -> new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"mode\":\"off\"}"))) {
            Thing thing = thing(fixture.host());
            thing.getConfiguration().put("enableMusicControl", false);
            var capture = new Capture(Set.of());
            var handler = new TwinklyTreeHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                capture.awaitOnline();
                int count = fixture.requests.size();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MUSIC_ENABLED), OnOffType.ON);
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MODE), new StringType("musicreactive"));
                assertEquals(count, fixture.requests.size());
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MODE), new StringType("movie"));
                assertEquals(1,
                        fixture.calls("led/mode").stream().filter(request -> "POST".equals(request.method())).count());
            } finally {
                handler.dispose();
            }
        }
    }

    @Test
    void musicDongleDefaultsToReadOnlyUntilOptedIn() throws Exception {
        assertFalse(new TwinklyTreeConfiguration().enableMusicControl);
        try (var fixture = new TwinklyHttpFixture(
                request -> new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"mode\":\"off\"}"))) {
            ThingUID uid = new ThingUID(THING_TYPE_MUSIC, "fixture");
            Thing thing = ThingBuilder.create(THING_TYPE_MUSIC, uid)
                    .withConfiguration(new Configuration(Map.of("host", fixture.host(), "refresh", BigDecimal.ZERO)))
                    .build();
            var capture = new Capture(Set.of());
            var handler = new TwinklyMusicHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                capture.awaitOnline();
                int count = fixture.requests.size();
                handler.handleCommand(new ChannelUID(uid, CHANNEL_SWITCH), OnOffType.ON);
                handler.handleCommand(new ChannelUID(uid, CHANNEL_MOOD), new DecimalType(1));
                assertEquals(count, fixture.requests.size());
                assertEquals(OnOffType.OFF, capture.states.get(CHANNEL_SWITCH));
                assertEquals(UnDefType.UNDEF, capture.states.get(CHANNEL_MOOD));
            } finally {
                handler.dispose();
            }
        }
    }

    @Test
    void fractionalMovieIdsAndUnknownModesDoNotReachTheNetwork() throws Exception {
        try (var fixture = new TwinklyHttpFixture(
                request -> new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"mode\":\"off\"}"))) {
            Thing thing = thing(fixture.host());
            var capture = new Capture(Set.of());
            var handler = new TwinklyTreeHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                capture.awaitOnline();
                int count = fixture.requests.size();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_CURRENT_MOVIE), new DecimalType("0.5"));
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MODE), new StringType("music"));
                assertEquals(count, fixture.requests.size());
            } finally {
                handler.dispose();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "http://127.0.0.1", "user@127.0.0.1", "127.0.0.1/path", "127.0.0.1:0",
            "127.0.0.1:65536", "127.0.0.1?query", "127.0.0.1#fragment" })
    void invalidHostConfigurationIsRejected(String host) {
        var configuration = new TwinklyTreeConfiguration();
        configuration.host = host;
        assertThrows(IllegalArgumentException.class, () -> configuration.getBaseURL("xled"));
    }

    @Test
    void loopbackPortsAndBracketedIpv6HostsAreAccepted() throws Exception {
        var configuration = new TwinklyTreeConfiguration();
        configuration.host = "127.0.0.1:18765";
        assertEquals("http://127.0.0.1:18765/xmusic/v1/", configuration.getBaseURL("xmusic").toString());
        configuration.host = "[::1]:18765";
        assertEquals("http://[::1]:18765/xled/v1/", configuration.getBaseURL("xled").toString());
    }

    private static class Capture implements InvocationHandler {
        final Map<String, State> states = new ConcurrentHashMap<>();
        final Set<String> linked;
        final CountDownLatch initialized = new CountDownLatch(1);
        volatile ThingStatusInfo status;

        Capture(Set<String> linked) {
            this.linked = linked;
        }

        ThingHandlerCallback callback() {
            return (ThingHandlerCallback) Proxy.newProxyInstance(ThingHandlerCallback.class.getClassLoader(),
                    new Class<?>[] { ThingHandlerCallback.class }, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] arguments) {
            switch (method.getName()) {
                case "stateUpdated":
                    states.put(((ChannelUID) arguments[0]).getId(), (State) arguments[1]);
                    break;
                case "statusUpdated":
                    status = (ThingStatusInfo) arguments[1];
                    if (status.getStatus() != ThingStatus.UNKNOWN) {
                        initialized.countDown();
                    }
                    break;
                case "isChannelLinked":
                    return linked.contains(((ChannelUID) arguments[0]).getId());
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy.equals(arguments[0]);
                case "toString":
                    return "Twinkly test callback";
            }
            return null;
        }

        void awaitOnline() throws InterruptedException {
            assertTrue(initialized.await(3, TimeUnit.SECONDS));
            assertEquals(ThingStatus.ONLINE, status.getStatus(), status.toString());
        }
    }
}
