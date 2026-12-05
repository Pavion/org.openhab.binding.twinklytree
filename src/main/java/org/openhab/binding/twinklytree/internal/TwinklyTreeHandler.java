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

import static org.openhab.binding.twinklytree.internal.TwinklyTreeBindingConstants.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.HSBType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonObject;

/**
 * Handles the light controller API. Music participation is independent of illumination mode.
 *
 * @author Maarten van Hulsentop - Initial contribution
 * @author Pavion - Refactoring for OH3
 * @author omatzyo - Twinkly Music API integration
 */
@NonNullByDefault
public class TwinklyTreeHandler extends BaseThingHandler {
    private static final Set<String> MODES = Set.of(MODE_OFF, MODE_COLOR, MODE_DEMO, MODE_EFFECT, MODE_MOVIE,
            MODE_PLAYLIST, MODE_RT, MODE_MUSIC_REACTIVE);

    private final Logger logger = LoggerFactory.getLogger(TwinklyTreeHandler.class);
    private @Nullable TwinklyApiClient client;
    private @Nullable ScheduledFuture<?> pollingJob;
    private boolean enableMusicControl;

    public TwinklyTreeHandler(Thing thing) {
        super(thing);
    }

    @Override
    public void initialize() {
        TwinklyTreeConfiguration config = getConfigAs(TwinklyTreeConfiguration.class);
        enableMusicControl = config.enableMusicControl;
        try {
            client = new TwinklyApiClient(config.getBaseURL("xled"), config.getTimeoutMillis());
        } catch (IOException | IllegalArgumentException e) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, e.getMessage());
            return;
        }
        updateStatus(ThingStatus.UNKNOWN);
        if (config.refresh > 0) {
            pollingJob = scheduler.scheduleWithFixedDelay(this::refreshState, 0, config.refresh, TimeUnit.SECONDS);
        } else {
            scheduler.execute(this::refreshState);
        }
    }

    @Override
    public synchronized void handleCommand(ChannelUID channelUID, Command command) {
        TwinklyApiClient api = client;
        if (api == null) {
            return;
        }
        String channel = channelUID.getId();
        try {
            if (command instanceof RefreshType
                    || (CHANNEL_MODE.equals(channel) && "REFRESH".equalsIgnoreCase(command.toFullString()))) {
                refreshChannel(api, channel);
                return;
            }
            JsonObject payload = new JsonObject();
            if (!enableMusicControl && (CHANNEL_MUSIC_ENABLED.equals(channel)
                    || (CHANNEL_MODE.equals(channel) && MODE_MUSIC_REACTIVE.equals(command.toFullString())))) {
                throw new IllegalArgumentException("Set enableMusicControl=true to enable experimental Music commands");
            }
            switch (channel) {
                case CHANNEL_SWITCH:
                    if (!(command instanceof OnOffType)) {
                        throw new IllegalArgumentException("Power accepts only ON or OFF");
                    }
                    payload.addProperty("mode", command == OnOffType.ON ? MODE_MOVIE : MODE_OFF);
                    api.post("led/mode", payload);
                    break;
                case CHANNEL_DIMMER:
                    if (!(command instanceof PercentType level)) {
                        throw new IllegalArgumentException("Brightness accepts a percentage");
                    }
                    payload.addProperty("mode", "enabled");
                    payload.addProperty("type", "A");
                    payload.addProperty("value", level.intValue());
                    api.post("led/out/brightness", payload);
                    break;
                case CHANNEL_MODE:
                    String mode = command.toFullString();
                    if (!MODES.contains(mode)) {
                        throw new IllegalArgumentException("Unknown light mode " + mode);
                    }
                    payload.addProperty("mode", mode);
                    api.post("led/mode", payload);
                    break;
                case CHANNEL_CURRENT_EFFECT:
                    int effect = integerCommand(command);
                    if (effect < 0) {
                        throw new IllegalArgumentException("Effect index must not be negative");
                    }
                    payload.addProperty("preset_id", effect);
                    payload.addProperty("effect_id", effect);
                    api.post("led/effects/current", payload);
                    break;
                case CHANNEL_CURRENT_MOVIE:
                    int movie = integerCommand(command);
                    if (movie < 0) {
                        throw new IllegalArgumentException("Movie index must not be negative");
                    }
                    payload.addProperty("id", movie);
                    api.post("movies/current", payload);
                    break;
                case CHANNEL_COLOR:
                    if (!(command instanceof HSBType color)) {
                        throw new IllegalArgumentException("Color accepts an HSB value");
                    }
                    payload.addProperty("hue", color.getHue().intValue());
                    payload.addProperty("saturation", Math.round(color.getSaturation().floatValue() * 2.55f));
                    payload.addProperty("value", Math.round(color.getBrightness().floatValue() * 2.55f));
                    api.post("led/color", payload);
                    break;
                case CHANNEL_MUSIC_ENABLED:
                    if (!(command instanceof OnOffType)) {
                        throw new IllegalArgumentException("Music participation accepts only ON or OFF");
                    }
                    payload.addProperty("enabled", command == OnOffType.ON ? 1 : 0);
                    api.post("music/enabled", payload);
                    break;
                default:
                    throw new IllegalArgumentException("This channel is read-only or unknown");
            }
            refreshChannel(api, channel);
        } catch (TwinklyApiException e) {
            if (isMusicChannel(channel) && e.isUnsupported()) {
                clearMusicStates();
                logger.debug("Music is not supported by this controller: {}", e.getMessage());
            } else if (e.isApplicationError()) {
                logger.warn("Twinkly rejected command on {}: {}", channel, e.getMessage());
            } else {
                communicationError(e);
            }
        } catch (IOException e) {
            communicationError(e);
        } catch (IllegalArgumentException e) {
            logger.warn("Ignoring invalid Twinkly command on {}: {}", channel, e.getMessage());
        }
    }

    static int integerCommand(Command command) {
        if (!(command instanceof DecimalType)) {
            throw new IllegalArgumentException("An integer command is required");
        }
        try {
            return new BigDecimal(command.toFullString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("An integer command is required", e);
        }
    }

    private synchronized void refreshState() {
        TwinklyApiClient api = client;
        if (api == null) {
            return;
        }
        try {
            refreshMode(api);
            for (Channel channel : getThing().getChannels()) {
                String id = channel.getUID().getId();
                if (isLinked(channel.getUID()) && !CHANNEL_MODE.equals(id) && !CHANNEL_SWITCH.equals(id)
                        && !isMusicChannel(id)) {
                    refreshChannel(api, id);
                }
            }
            updateStatus(ThingStatus.ONLINE);
        } catch (IOException e) {
            communicationError(e);
            return;
        }
        if (isLinked(CHANNEL_MUSIC_ENABLED) || isLinked(CHANNEL_MUSIC_ACTIVE)) {
            try {
                refreshMusic(api);
            } catch (IOException e) {
                // A missing optional Music API must not take an otherwise working light Thing offline.
                clearMusicStates();
                logger.debug("Unable to read optional Music channels: {}", e.getMessage());
            }
        }
    }

    private void refreshChannel(TwinklyApiClient api, String channel) throws IOException {
        switch (channel) {
            case CHANNEL_SWITCH:
            case CHANNEL_MODE:
                refreshMode(api);
                break;
            case CHANNEL_DIMMER:
                String mode = refreshMode(api);
                int brightness = TwinklyApiClient.requiredInt(api.get("led/out/brightness"), "value");
                if (brightness < 0 || brightness > 100) {
                    throw new IOException("Twinkly returned brightness outside 0..100");
                }
                updateState(CHANNEL_DIMMER, MODE_OFF.equals(mode) ? PercentType.ZERO : new PercentType(brightness));
                break;
            case CHANNEL_CURRENT_EFFECT:
                JsonObject effect = api.get("led/effects/current");
                updateState(CHANNEL_CURRENT_EFFECT, new DecimalType(
                        TwinklyApiClient.requiredInt(effect, effect.has("preset_id") ? "preset_id" : "effect_id")));
                break;
            case CHANNEL_CURRENT_MOVIE:
                updateState(CHANNEL_CURRENT_MOVIE,
                        new DecimalType(TwinklyApiClient.requiredInt(api.get("movies/current"), "id")));
                break;
            case CHANNEL_COLOR:
                JsonObject color = api.get("led/color");
                int hue = TwinklyApiClient.requiredInt(color, "hue");
                int saturation = TwinklyApiClient.requiredInt(color, "saturation");
                int value = TwinklyApiClient.requiredInt(color, "value");
                if (hue < 0 || hue > 360 || saturation < 0 || saturation > 255 || value < 0 || value > 255) {
                    throw new IOException("Twinkly returned an invalid HSB color");
                }
                updateState(CHANNEL_COLOR, new HSBType(new DecimalType(hue),
                        new PercentType(Math.round(saturation / 2.55f)), new PercentType(Math.round(value / 2.55f))));
                break;
            case CHANNEL_MUSIC_ENABLED:
            case CHANNEL_MUSIC_ACTIVE:
                refreshMusic(api);
                refreshMode(api);
                break;
            default:
                return;
        }
        updateStatus(ThingStatus.ONLINE);
    }

    private String refreshMode(TwinklyApiClient api) throws IOException {
        String mode = TwinklyApiClient.requiredString(api.get("led/mode"), "mode");
        updateState(CHANNEL_MODE, new StringType(mode));
        updateState(CHANNEL_SWITCH, MODE_OFF.equals(mode) ? OnOffType.OFF : OnOffType.ON);
        return mode;
    }

    private void refreshMusic(TwinklyApiClient api) throws IOException {
        JsonObject music = api.get("music/enabled");
        boolean enabled = TwinklyApiClient.requiredFlag(music, "enabled");
        boolean active = TwinklyApiClient.requiredFlag(music, "active");
        updateState(CHANNEL_MUSIC_ENABLED, enabled ? OnOffType.ON : OnOffType.OFF);
        updateState(CHANNEL_MUSIC_ACTIVE, active ? OnOffType.ON : OnOffType.OFF);
    }

    private boolean isMusicChannel(String channel) {
        return CHANNEL_MUSIC_ENABLED.equals(channel) || CHANNEL_MUSIC_ACTIVE.equals(channel);
    }

    private void clearMusicStates() {
        updateState(CHANNEL_MUSIC_ENABLED, UnDefType.UNDEF);
        updateState(CHANNEL_MUSIC_ACTIVE, UnDefType.UNDEF);
    }

    private void communicationError(IOException e) {
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, e.getMessage());
        logger.debug("Twinkly communication failed: {}", e.getMessage());
    }

    @Override
    public synchronized void dispose() {
        ScheduledFuture<?> job = pollingJob;
        if (job != null) {
            job.cancel(true);
        }
        pollingJob = null;
        client = null;
    }
}
