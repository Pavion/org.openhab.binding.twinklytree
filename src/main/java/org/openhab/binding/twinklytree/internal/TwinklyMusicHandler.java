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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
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
public class TwinklyMusicHandler extends AbstractTwinklyHandler<TwinklyMusicApi> {
    private final Logger logger = LoggerFactory.getLogger(TwinklyMusicHandler.class);

    public TwinklyMusicHandler(Thing thing) {
        super(thing, "xmusic");
    }

    @Override
    protected TwinklyMusicApi createApi(TwinklyApiClient client) {
        return new TwinklyMusicApi(client);
    }

    @Override
    protected void executeCommand(Operation operation, ChannelUID channelUID, Command command) {
        TwinklyMusicApi music = operation.api;
        try {
            if (command instanceof RefreshType) {
                publish(operation, music.readState());
            } else if (!operation.musicControl) {
                logger.warn("Set enableMusicControl=true to enable experimental Twinkly Music commands");
            } else if (CHANNEL_SWITCH.equals(channelUID.getId()) && command instanceof OnOffType) {
                publish(operation, music.setPower(command == OnOffType.ON));
            } else if (CHANNEL_MOOD.equals(channelUID.getId())) {
                publish(operation, music.selectMood(TwinklyTreeHandler.integerCommand(command)));
            } else {
                logger.warn("Ignoring invalid command on read-only or unknown Music channel {}", channelUID.getId());
            }
        } catch (TwinklyApiException e) {
            if (e.isApplicationError()) {
                logger.warn("Twinkly Music rejected the command: {}", e.getMessage());
            } else {
                communicationError(operation, e);
            }
        } catch (IOException e) {
            communicationError(operation, e);
        } catch (IllegalArgumentException e) {
            logger.warn("Ignoring invalid Twinkly Music command: {}", e.getMessage());
        }
    }

    @Override
    protected void refreshState(Operation operation) {
        try {
            publish(operation, operation.api.readState());
        } catch (IOException e) {
            communicationError(operation, e);
        }
    }

    private void publish(Operation operation, TwinklyMusicApi.State state) {
        operation.state(CHANNEL_MODE, new StringType(state.mode()));
        operation.state(CHANNEL_SWITCH, "off".equals(state.mode()) ? OnOffType.OFF : OnOffType.ON);
        Integer mood = state.mood();
        Integer effect = state.effect();
        operation.state(CHANNEL_MOOD, mood == null ? UnDefType.UNDEF : new DecimalType(mood));
        operation.state(CHANNEL_CURRENT_EFFECT, effect == null ? UnDefType.UNDEF : new DecimalType(effect));
        operation.online();
    }

    private void communicationError(Operation operation, IOException e) {
        operation.offline(e);
        operation.state(CHANNEL_SWITCH, UnDefType.UNDEF);
        operation.state(CHANNEL_MODE, UnDefType.UNDEF);
        operation.state(CHANNEL_MOOD, UnDefType.UNDEF);
        operation.state(CHANNEL_CURRENT_EFFECT, UnDefType.UNDEF);
        logger.debug("Twinkly Music communication failed: {}", e.getMessage());
    }
}
