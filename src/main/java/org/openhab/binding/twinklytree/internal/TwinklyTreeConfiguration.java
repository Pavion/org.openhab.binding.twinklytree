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

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;

/**
 * The {@link TwinklyTreeConfiguration} class contains fields mapping thing configuration parameters.
 *
 * @author Maarten van Hulsentop - Initial contribution
 * @author omatzyo - Twinkly Music API integration
 */
public class TwinklyTreeConfiguration {

    public String host = "";
    public int refresh = 0;
    public int timeout = 5;
    public boolean enableMusicControl = false;

    public URL getBaseURL(String api) throws MalformedURLException {
        if (host.isBlank() || host.contains("/") || host.contains("@") || host.contains("?") || host.contains("#")) {
            throw new IllegalArgumentException("Specify only a hostname or IP address, with an optional port");
        }
        try {
            URI uri = new URI("http://" + host + "/" + api + "/v1/");
            if (uri.getHost() == null || uri.getPort() > 65535 || uri.getPort() == 0) {
                throw new IllegalArgumentException("Invalid Twinkly hostname or port");
            }
            return uri.toURL();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid Twinkly hostname", e);
        }
    }

    public int getTimeoutMillis() {
        if (timeout < 1 || timeout > 60) {
            throw new IllegalArgumentException("HTTP timeout must be between 1 and 60 seconds");
        }
        if (refresh < 0) {
            throw new IllegalArgumentException("Refresh rate must not be negative");
        }
        return timeout * 1000;
    }
}
