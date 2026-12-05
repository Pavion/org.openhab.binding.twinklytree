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

/**
 * A rejected HTTP or application request, without credentials or response bodies in its message.
 *
 * @author omatzyo - Initial contribution
 */
@NonNullByDefault
public class TwinklyApiException extends IOException {
    private static final long serialVersionUID = 1L;

    private final int httpStatus;
    private final int apiCode;

    TwinklyApiException(String path, int httpStatus, int apiCode) {
        super(apiCode == 0 ? "Twinkly HTTP " + httpStatus + " for " + path
                : "Twinkly API code " + apiCode + " for " + path);
        this.httpStatus = httpStatus;
        this.apiCode = apiCode;
    }

    public boolean isUnauthorized() {
        return httpStatus == 401;
    }

    public boolean isUnsupported() {
        return httpStatus == 404 || httpStatus == 405 || httpStatus == 501;
    }

    public boolean isApplicationError() {
        return apiCode != 0;
    }
}
