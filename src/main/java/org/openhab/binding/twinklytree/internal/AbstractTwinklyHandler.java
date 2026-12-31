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
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.State;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs polls and ordered commands on the openHAB scheduler. Only lifecycle changes, queue operations and
 * publication hold the handler monitor. A command supersedes an in-flight poll, never another command.
 * Identity checks ensure that work from an obsolete device or operation cannot publish state.
 *
 * @author omatzyo - Initial contribution
 */
@NonNullByDefault
abstract class AbstractTwinklyHandler<T> extends BaseThingHandler {
    private static final int MAX_PENDING_COMMANDS = 64;

    private final Logger logger = LoggerFactory.getLogger(AbstractTwinklyHandler.class);
    private final String apiRoot;
    private final Queue<Consumer<Operation>> pending = new ArrayDeque<>();
    private @Nullable TwinklyApiClient client;
    private @Nullable T api;
    private boolean enableMusicControl;
    private boolean repeatInitialRead;
    private @Nullable ScheduledFuture<?> pollingJob;
    private @Nullable Future<?> commandJob;
    private @Nullable Operation current;

    AbstractTwinklyHandler(Thing thing, String apiRoot) {
        super(thing);
        this.apiRoot = apiRoot;
    }

    protected abstract T createApi(TwinklyApiClient client);

    protected abstract void refreshState(Operation operation);

    protected abstract void executeCommand(Operation operation, ChannelUID channelUID, Command command);

    @Override
    public synchronized void initialize() {
        stopJobs();
        TwinklyTreeConfiguration config = getConfigAs(TwinklyTreeConfiguration.class);
        TwinklyApiClient transport;
        try {
            transport = new TwinklyApiClient(config.getBaseURL(apiRoot), config.getTimeoutMillis());
        } catch (IOException | IllegalArgumentException e) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, e.getMessage());
            return;
        }
        client = transport;
        T device = createApi(transport);
        api = device;
        enableMusicControl = config.enableMusicControl;
        updateStatus(ThingStatus.UNKNOWN);
        boolean once = config.refresh == 0;
        Runnable poll = () -> poll(device, once);
        pollingJob = config.refresh > 0 ? scheduler.scheduleWithFixedDelay(poll, 0, config.refresh, TimeUnit.SECONDS)
                : scheduler.schedule(poll, 0, TimeUnit.SECONDS);
    }

    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    private void poll(T device, boolean once) {
        Operation poll;
        synchronized (this) {
            if (device != api) {
                return;
            }
            if (commandJob != null) {
                repeatInitialRead = once;
                return;
            }
            poll = new Operation(device);
            current = poll;
        }
        try {
            refreshState(poll);
        } catch (RuntimeException e) {
            logger.warn("Twinkly refresh failed for {}", getThing().getUID(), e);
        }
        synchronized (this) {
            if (current == poll) {
                current = null;
            } else if (once && api == device) {
                // A command overtook the only scheduled read. Retry after both jobs finish.
                repeatInitialRead = true;
                resumeInitialRead(device);
            }
        }
    }

    private void resumeInitialRead(T device) {
        if (repeatInitialRead && commandJob == null) {
            repeatInitialRead = false;
            pollingJob = scheduler.schedule(() -> poll(device, true), 0, TimeUnit.SECONDS);
        }
    }

    @Override
    public synchronized void handleCommand(ChannelUID channelUID, Command command) {
        @Nullable
        T device = api;
        if (device == null) {
            return;
        }
        if (pending.size() >= MAX_PENDING_COMMANDS) {
            logger.warn("Twinkly command queue full for {}, ignoring command on {}", getThing().getUID(), channelUID);
            return;
        }
        pending.add(operation -> executeCommand(operation, channelUID, command));
        if (commandJob == null) {
            current = null;
            commandJob = scheduler.submit(() -> runCommands(device));
        }
    }

    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    private void runCommands(T device) {
        while (true) {
            Operation operation;
            Consumer<Operation> task;
            synchronized (this) {
                if (api != device) {
                    return;
                }
                if (pending.isEmpty()) {
                    commandJob = null;
                    current = null;
                    resumeInitialRead(device);
                    return;
                }
                task = pending.remove();
                operation = new Operation(device);
                current = operation;
            }
            try {
                task.accept(operation);
            } catch (RuntimeException e) {
                logger.warn("Twinkly command failed for {}", getThing().getUID(), e);
            }
        }
    }

    @Override
    public synchronized void dispose() {
        stopJobs();
        super.dispose();
    }

    private void stopJobs() {
        current = null;
        api = null;
        repeatInitialRead = false;
        pending.clear();
        TwinklyApiClient transport = client;
        if (transport != null) {
            transport.close();
            client = null;
        }
        Future<?> poll = pollingJob;
        if (poll != null) {
            poll.cancel(true);
            pollingJob = null;
        }
        Future<?> commands = commandJob;
        if (commands != null) {
            commands.cancel(true);
            commandJob = null;
        }
    }

    /** Check and publish under the same lock so late results cannot cross a dispose or reinitialization. */
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    protected final class Operation {
        final T api;
        final boolean musicControl;

        private Operation(T device) {
            api = device;
            musicControl = enableMusicControl;
        }

        boolean isCurrent() {
            synchronized (AbstractTwinklyHandler.this) {
                return current == this;
            }
        }

        void state(String channel, State value) {
            synchronized (AbstractTwinklyHandler.this) {
                if (current == this) {
                    updateState(channel, value);
                }
            }
        }

        void online() {
            synchronized (AbstractTwinklyHandler.this) {
                if (current == this) {
                    updateStatus(ThingStatus.ONLINE);
                }
            }
        }

        void offline(IOException e) {
            synchronized (AbstractTwinklyHandler.this) {
                if (current == this) {
                    updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, e.getMessage());
                }
            }
        }
    }
}
