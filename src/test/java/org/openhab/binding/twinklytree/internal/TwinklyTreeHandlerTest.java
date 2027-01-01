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
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.openhab.core.types.Command;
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
            var handler = new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                capture.awaitOnline();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MUSIC_ENABLED), RefreshType.REFRESH);
                handler.probe.awaitCommand();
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
            var handler = new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                capture.awaitOnline();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MUSIC_ENABLED), OnOffType.ON);
                handler.probe.awaitCommand();
                assertEquals(1, enabled.get());
                assertEquals(OnOffType.ON, capture.states.get(CHANNEL_MUSIC_ENABLED));
                assertEquals(OnOffType.OFF, capture.states.get(CHANNEL_MUSIC_ACTIVE));
                assertEquals(OnOffType.OFF, capture.states.get(CHANNEL_SWITCH));
                assertTrue(fixture.calls("led/mode").stream().allMatch(request -> "GET".equals(request.method())));
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MUSIC_ENABLED), OnOffType.OFF);
                handler.probe.awaitCommand();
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
            var handler = new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                capture.awaitOnline();
                int count = fixture.requests.size();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_DIMMER), OnOffType.ON);
                handler.probe.awaitCommand();
                assertEquals(count, fixture.requests.size());
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_DIMMER), PercentType.ZERO);
                handler.probe.awaitCommand();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_CURRENT_MOVIE), new DecimalType(0));
                handler.probe.awaitCommand();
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
    void noCurrentMovieDoesNotTakeLightOfflineAndRefreshCanRecoverMovieZero() throws Exception {
        AtomicBoolean joined = new AtomicBoolean(true);
        try (var fixture = new TwinklyHttpFixture(request -> {
            if (request.path().endsWith("movies/current")) {
                return joined.get() ? new TwinklyHttpFixture.Reply(204, "")
                        : new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"id\":0}");
            }
            return mode("off");
        })) {
            Thing thing = thing(fixture.host());
            var capture = new Capture(Set.of(CHANNEL_CURRENT_MOVIE));
            var handler = new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                capture.awaitOnline();
                assertEquals(new DecimalType(-1), capture.states.get(CHANNEL_CURRENT_MOVIE));
                assertEquals(OnOffType.OFF, capture.states.get(CHANNEL_SWITCH));
                joined.set(false);
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_CURRENT_MOVIE), RefreshType.REFRESH);
                handler.probe.awaitCommand();
                assertEquals(new DecimalType(0), capture.states.get(CHANNEL_CURRENT_MOVIE));
                assertEquals(ThingStatus.ONLINE, capture.status.getStatus());
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_CURRENT_MOVIE), new DecimalType(-1));
                handler.probe.awaitCommand();
                assertTrue(fixture.calls("movies/current").stream().allMatch(r -> "GET".equals(r.method())));
                assertTrue(fixture.calls("led/mode").stream().allMatch(r -> "GET".equals(r.method())));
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
            var handler = new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                capture.awaitOnline();
                int count = fixture.requests.size();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MUSIC_ENABLED), OnOffType.ON);
                handler.probe.awaitCommand();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MODE), new StringType("musicreactive"));
                handler.probe.awaitCommand();
                assertEquals(count, fixture.requests.size());
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MODE), new StringType("movie"));
                handler.probe.awaitCommand();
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
            var handler = new MusicHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                capture.awaitOnline();
                int count = fixture.requests.size();
                handler.handleCommand(new ChannelUID(uid, CHANNEL_SWITCH), OnOffType.ON);
                handler.probe.awaitCommand();
                handler.handleCommand(new ChannelUID(uid, CHANNEL_MOOD), new DecimalType(1));
                handler.probe.awaitCommand();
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
            var handler = new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                capture.awaitOnline();
                int count = fixture.requests.size();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_CURRENT_MOVIE), new DecimalType("0.5"));
                handler.probe.awaitCommand();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MODE), new StringType("music"));
                handler.probe.awaitCommand();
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

    private static Thing device(boolean music, String host, int refresh) {
        Thing thing = music ? ThingBuilder.create(THING_TYPE_MUSIC, "fixture").build() : thing(host);
        Configuration config = thing.getConfiguration();
        config.put("host", host);
        config.put("refresh", BigDecimal.valueOf(refresh));
        config.put("timeout", BigDecimal.TEN);
        config.put("enableMusicControl", true);
        return thing;
    }

    private static Probe probe(AbstractTwinklyHandler<?> handler) {
        return handler instanceof MusicHandler music ? music.probe : ((LightHandler) handler).probe;
    }

    private static class Gate {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        void block() {
            entered.countDown();
            try {
                assertTrue(release.await(8, TimeUnit.SECONDS), "Fixture was never released");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static TwinklyHttpFixture.Reply mode(String value) {
        return new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"mode\":\"" + value + "\"}");
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void commandCompletesWhilePollIsBlockedAndLateReadCannotOverwriteIt(boolean music) throws Exception {
        Gate gate = new Gate();
        AtomicBoolean first = new AtomicBoolean(true);
        try (var fixture = new TwinklyHttpFixture(request -> {
            if (first.getAndSet(false)) {
                gate.block();
                return mode("off");
            }
            return mode(music ? "v2" : "movie");
        })) {
            Thing thing = device(music, fixture.host(), 60);
            var capture = new Capture(Set.of());
            var handler = music ? new MusicHandler(thing) : new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                assertTrue(gate.entered.await(3, TimeUnit.SECONDS));
                assertTimeoutPreemptively(Duration.ofSeconds(2),
                        () -> handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_SWITCH), OnOffType.ON));
                probe(handler).awaitCommand();
                assertEquals(OnOffType.ON, capture.states.get(CHANNEL_SWITCH));
                int before = capture.publications.get();
                gate.release.countDown();
                probe(handler).awaitPoll();
                assertEquals(before, capture.publications.get());
                assertEquals(1, fixture.logins.get());
                assertEquals(1, fixture.calls("/mode").stream().filter(r -> r.method().equals("POST")).count());
            } finally {
                gate.release.countDown();
                handler.dispose();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void disposeAndReinitializeIgnoreLateFailureFromOldConnection(boolean music) throws Exception {
        Gate gate = new Gate();
        AtomicBoolean first = new AtomicBoolean(true);
        try (var fixture = new TwinklyHttpFixture(request -> {
            if (first.getAndSet(false)) {
                gate.block();
                return new TwinklyHttpFixture.Reply(503, "");
            }
            return mode("off");
        })) {
            Thing thing = device(music, fixture.host(), 0);
            var capture = new Capture(Set.of());
            var handler = music ? new MusicHandler(thing) : new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                assertTrue(gate.entered.await(3, TimeUnit.SECONDS));
                assertTimeoutPreemptively(Duration.ofSeconds(2), handler::dispose);
                handler.setCallback(capture.callback());
                handler.initialize();
                capture.awaitOnline();
                int before = capture.publications.get();
                gate.release.countDown();
                probe(handler).awaitPoll();
                probe(handler).awaitPoll();
                assertEquals(before, capture.publications.get());
                assertEquals(ThingStatus.ONLINE, capture.status.getStatus());
                assertEquals(OnOffType.OFF, capture.states.get(CHANNEL_SWITCH));
            } finally {
                gate.release.countDown();
                handler.dispose();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void disposingDuringWriteDropsQueuedCommandAndStopsReadback(boolean music) throws Exception {
        Gate gate = new Gate();
        try (var fixture = new TwinklyHttpFixture(request -> {
            if ("POST".equals(request.method())) {
                gate.block();
            }
            return mode("off");
        })) {
            Thing thing = device(music, fixture.host(), 60);
            var capture = new Capture(Set.of());
            var handler = music ? new MusicHandler(thing) : new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                probe(handler).awaitPoll();
                ChannelUID power = new ChannelUID(thing.getUID(), CHANNEL_SWITCH);
                handler.handleCommand(power, OnOffType.ON);
                assertTrue(gate.entered.await(3, TimeUnit.SECONDS));
                handler.handleCommand(power, OnOffType.OFF);
                assertTimeoutPreemptively(Duration.ofSeconds(2), handler::dispose);
                int before = capture.publications.get();
                handler.handleCommand(power, OnOffType.ON);
                gate.release.countDown();
                probe(handler).awaitCommand();
                assertEquals(before, capture.publications.get());
                assertEquals(List.of("GET", "POST"),
                        fixture.calls("/mode").stream().map(TwinklyHttpFixture.Request::method).toList());
            } finally {
                gate.release.countDown();
                handler.dispose();
            }
        }
    }

    @Test
    void aCommandInterruptingTheOnlyInitialReadStillPopulatesLinkedChannels() throws Exception {
        Gate gate = new Gate();
        AtomicBoolean first = new AtomicBoolean(true);
        try (var fixture = new TwinklyHttpFixture(request -> {
            if (first.getAndSet(false)) {
                gate.block();
                return mode("off");
            }
            if (request.path().endsWith("movies/current")) {
                return new TwinklyHttpFixture.Reply(200, "{\"code\":1000,\"id\":7}");
            }
            return mode("movie");
        })) {
            Thing thing = device(false, fixture.host(), 0);
            var capture = new Capture(Set.of(CHANNEL_CURRENT_MOVIE));
            var handler = new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                assertTrue(gate.entered.await(3, TimeUnit.SECONDS));
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_SWITCH), OnOffType.ON);
                handler.probe.awaitCommand();
                gate.release.countDown();
                handler.probe.awaitPoll();
                handler.probe.awaitPoll();
                assertEquals(new DecimalType(7), capture.states.get(CHANNEL_CURRENT_MOVIE));
                assertEquals(1, fixture.calls("movies/current").size());
            } finally {
                gate.release.countDown();
                handler.dispose();
            }
        }
    }

    @Test
    void lateUnauthorizedPollReusesTokenAlreadyRenewedByCommand() throws Exception {
        Gate gate = new Gate();
        try (var fixture = new TwinklyHttpFixture(request -> {
            if ("token-1".equals(request.token())) {
                if ("GET".equals(request.method())) {
                    gate.block();
                }
                return new TwinklyHttpFixture.Reply(401, "");
            }
            return mode("movie");
        })) {
            Thing thing = device(false, fixture.host(), 60);
            var capture = new Capture(Set.of());
            var handler = new LightHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                assertTrue(gate.entered.await(3, TimeUnit.SECONDS));
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_SWITCH), OnOffType.ON);
                handler.probe.awaitCommand();
                assertEquals(OnOffType.ON, capture.states.get(CHANNEL_SWITCH));
                gate.release.countDown();
                handler.probe.awaitPoll();
                assertEquals(2, fixture.logins.get());
                assertEquals(List.of("token-1", "token-2"), fixture.calls("/mode").stream()
                        .filter(r -> "POST".equals(r.method())).map(TwinklyHttpFixture.Request::token).toList());
                assertEquals("token-2", fixture.calls("/mode").getLast().token());
            } finally {
                gate.release.countDown();
                handler.dispose();
            }
        }
    }

    @Test
    void powerOnWaitsForQueuedMoodSelectionAndAppliesItOnce() throws Exception {
        Gate gate = new Gate();
        AtomicInteger reads = new AtomicInteger();
        AtomicBoolean on = new AtomicBoolean();
        try (var fixture = new TwinklyHttpFixture(request -> {
            if ("POST".equals(request.method())) {
                on.set(true);
            } else if (reads.incrementAndGet() == 2) {
                gate.block();
            }
            return mode(on.get() ? "v2" : "off");
        })) {
            Thing thing = device(true, fixture.host(), 0);
            var capture = new Capture(Set.of());
            var handler = new MusicHandler(thing);
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_MOOD), new DecimalType(3));
                assertTrue(gate.entered.await(3, TimeUnit.SECONDS));
                assertTimeoutPreemptively(Duration.ofSeconds(2),
                        () -> handler.handleCommand(new ChannelUID(thing.getUID(), CHANNEL_SWITCH), OnOffType.ON));
                gate.release.countDown();
                handler.probe.awaitCommand();
                handler.probe.awaitCommand();
                var writes = fixture.calls("/mode").stream().filter(r -> "POST".equals(r.method())).toList();
                assertEquals(1, writes.size());
                var config = writes.getFirst().json().getAsJsonObject("config");
                assertEquals(3, config.get("mood_index").getAsInt());
                assertEquals(-1, config.get("effect_index").getAsInt());
                assertEquals(OnOffType.ON, capture.states.get(CHANNEL_SWITCH));
            } finally {
                gate.release.countDown();
                handler.dispose();
            }
        }
    }

    @Test
    void periodicPollRecoversAfterAnOutageAndStopsOnDispose() throws Exception {
        AtomicBoolean unavailable = new AtomicBoolean(true);
        try (var fixture = new TwinklyHttpFixture(
                request -> unavailable.get() ? new TwinklyHttpFixture.Reply(503, "") : mode("movie"))) {
            Thing thing = device(false, fixture.host(), 1);
            var handler = new LightHandler(thing);
            var capture = new Capture(Set.of());
            try {
                handler.setCallback(capture.callback());
                handler.initialize();
                handler.probe.awaitPoll();
                assertEquals(ThingStatus.OFFLINE, capture.status.getStatus());
                unavailable.set(false);
                handler.probe.awaitPoll();
                assertEquals(ThingStatus.ONLINE, capture.status.getStatus());
                assertEquals(OnOffType.ON, capture.states.get(CHANNEL_SWITCH));
            } finally {
                handler.dispose();
            }
            assertFalse(handler.probe.polls.tryAcquire(1500, TimeUnit.MILLISECONDS));
            assertEquals(2, fixture.calls("/mode").size());
        }
    }

    private static class Probe {
        final Semaphore polls = new Semaphore(0);
        final Semaphore commands = new Semaphore(0);

        void awaitPoll() throws InterruptedException {
            assertTrue(polls.tryAcquire(3, TimeUnit.SECONDS), "Poll did not finish");
        }

        void awaitCommand() throws InterruptedException {
            assertTrue(commands.tryAcquire(3, TimeUnit.SECONDS), "Command did not finish");
        }
    }

    private static class LightHandler extends TwinklyTreeHandler {
        final Probe probe = new Probe();

        LightHandler(Thing thing) {
            super(thing);
        }

        @Override
        protected void refreshState(Operation operation) {
            super.refreshState(operation);
            probe.polls.release();
        }

        @Override
        protected void executeCommand(Operation operation, ChannelUID channelUID, Command command) {
            super.executeCommand(operation, channelUID, command);
            probe.commands.release();
        }
    }

    private static class MusicHandler extends TwinklyMusicHandler {
        final Probe probe = new Probe();

        MusicHandler(Thing thing) {
            super(thing);
        }

        @Override
        protected void refreshState(Operation operation) {
            super.refreshState(operation);
            probe.polls.release();
        }

        @Override
        protected void executeCommand(Operation operation, ChannelUID channelUID, Command command) {
            super.executeCommand(operation, channelUID, command);
            probe.commands.release();
        }
    }

    private static class Capture implements InvocationHandler {
        final Map<String, State> states = new ConcurrentHashMap<>();
        final Set<String> linked;
        final CountDownLatch initialized = new CountDownLatch(1);
        final AtomicInteger publications = new AtomicInteger();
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
                    publications.incrementAndGet();
                    states.put(((ChannelUID) arguments[0]).getId(), (State) arguments[1]);
                    break;
                case "statusUpdated":
                    publications.incrementAndGet();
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
