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
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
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

/**
 * Controls a separate Twinkly Music dongle through its xmusic API.
 * 
 * @author omatzyo - Initial contribution
 */
@NonNullByDefault
public class TwinklyMusicHandler extends BaseThingHandler {
    private final Logger logger = LoggerFactory.getLogger(TwinklyMusicHandler.class);
    private @Nullable TwinklyMusicApi api;
    private @Nullable ScheduledFuture<?> pollingJob;
    private boolean enableMusicControl;

    public TwinklyMusicHandler(Thing thing) {
        super(thing);
    }

    @Override
    public void initialize() {
        TwinklyTreeConfiguration config = getConfigAs(TwinklyTreeConfiguration.class);
        enableMusicControl = config.enableMusicControl;
        try {
            api = new TwinklyMusicApi(new TwinklyApiClient(config.getBaseURL("xmusic"), config.getTimeoutMillis()));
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
        TwinklyMusicApi music = api;
        if (music == null) {
            return;
        }
        try {
            if (command instanceof RefreshType) {
                publish(music.readState());
            } else if (!enableMusicControl) {
                logger.warn("Set enableMusicControl=true to enable experimental Twinkly Music commands");
            } else if (CHANNEL_SWITCH.equals(channelUID.getId()) && command instanceof OnOffType) {
                publish(music.setPower(command == OnOffType.ON));
            } else if (CHANNEL_MOOD.equals(channelUID.getId())) {
                publish(music.selectMood(TwinklyTreeHandler.integerCommand(command)));
            } else {
                logger.warn("Ignoring invalid command on read-only or unknown Music channel {}", channelUID.getId());
            }
        } catch (TwinklyApiException e) {
            if (e.isApplicationError()) {
                logger.warn("Twinkly Music rejected the command: {}", e.getMessage());
            } else {
                communicationError(e);
            }
        } catch (IOException e) {
            communicationError(e);
        } catch (IllegalArgumentException e) {
            logger.warn("Ignoring invalid Twinkly Music command: {}", e.getMessage());
        }
    }

    private synchronized void refreshState() {
        TwinklyMusicApi music = api;
        if (music == null) {
            return;
        }
        try {
            publish(music.readState());
        } catch (IOException e) {
            communicationError(e);
        }
    }

    private void publish(TwinklyMusicApi.State state) {
        updateState(CHANNEL_MODE, new StringType(state.mode()));
        updateState(CHANNEL_SWITCH, "off".equals(state.mode()) ? OnOffType.OFF : OnOffType.ON);
        Integer mood = state.mood();
        Integer effect = state.effect();
        updateState(CHANNEL_MOOD, mood == null ? UnDefType.UNDEF : new DecimalType(mood));
        updateState(CHANNEL_CURRENT_EFFECT, effect == null ? UnDefType.UNDEF : new DecimalType(effect));
        updateStatus(ThingStatus.ONLINE);
    }

    private void communicationError(IOException e) {
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, e.getMessage());
        updateState(CHANNEL_SWITCH, UnDefType.UNDEF);
        updateState(CHANNEL_MODE, UnDefType.UNDEF);
        updateState(CHANNEL_MOOD, UnDefType.UNDEF);
        updateState(CHANNEL_CURRENT_EFFECT, UnDefType.UNDEF);
        logger.debug("Twinkly Music communication failed: {}", e.getMessage());
    }

    @Override
    public synchronized void dispose() {
        ScheduledFuture<?> job = pollingJob;
        if (job != null) {
            job.cancel(true);
        }
        pollingJob = null;
        api = null;
    }
}
