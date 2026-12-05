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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.thing.ThingTypeUID;

/**
 * The {@link TwinklyTreeBindingConstants} class defines common constants, which are
 * used across the whole binding.
 *
 * @author Maarten van Hulsentop - Initial contribution
 * @author Pavion - Refactoring for OH3
 * @author omatzyo - Twinkly Music API integration
 */
@NonNullByDefault
public class TwinklyTreeBindingConstants {

    private static final String BINDING_ID = "twinklytree";

    // List of all Thing Type UIDs
    public static final ThingTypeUID THING_TYPE_TWINKLY = new ThingTypeUID(BINDING_ID, "twinkly");
    public static final ThingTypeUID THING_TYPE_MUSIC = new ThingTypeUID(BINDING_ID, "music");

    // List of all Channel ids
    public static final String CHANNEL_SWITCH = "switch";
    public static final String CHANNEL_DIMMER = "dimmer";
    public static final String CHANNEL_MODE = "mode";
    public static final String CHANNEL_CURRENT_EFFECT = "currenteffect";
    public static final String CHANNEL_CURRENT_MOVIE = "currentmovie";
    public static final String CHANNEL_COLOR = "color";
    public static final String CHANNEL_MUSIC_ENABLED = "musicenabled";
    public static final String CHANNEL_MUSIC_ACTIVE = "musicactive";
    public static final String CHANNEL_MOOD = "mood";

    public static final String MODE_OFF = "off";
    public static final String MODE_COLOR = "color";
    public static final String MODE_DEMO = "demo";
    public static final String MODE_EFFECT = "effect";
    public static final String MODE_MOVIE = "movie";
    public static final String MODE_PLAYLIST = "playlist";
    public static final String MODE_RT = "rt";
    public static final String MODE_MUSIC_REACTIVE = "musicreactive";
}
