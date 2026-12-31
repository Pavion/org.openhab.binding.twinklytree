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
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;

/**
 * A local protocol fixture; no real device or network service is contacted.
 *
 * @author omatzyo - Initial contribution
 */
final class TwinklyHttpFixture implements AutoCloseable {
    record Request(String method, String path, String token, String contentType, String body) {
        JsonObject json() {
            return JsonParser.parseString(body).getAsJsonObject();
        }
    }

    record Reply(int status, String body, long delayMillis) {
        Reply(int status, String body) {
            this(status, body, 0);
        }
    }

    final List<Request> requests = new CopyOnWriteArrayList<>();
    final AtomicInteger logins = new AtomicInteger();
    volatile Reply verifyReply = new Reply(200, "{\"code\":1000}");
    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    TwinklyHttpFixture(Function<Request, Reply> responder) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try (exchange) {
                Request request = new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("X-Auth-Token"),
                        exchange.getRequestHeaders().getFirst("Content-Type"),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                requests.add(request);
                Reply reply;
                if (request.path().endsWith("/login")) {
                    int count = logins.incrementAndGet();
                    reply = new Reply(200, "{\"code\":1000,\"authentication_token\":\"token-" + count
                            + "\",\"authentication_token_expires_in\":3600,\"challenge-response\":\"challenge\"}");
                } else if (request.path().endsWith("/verify")) {
                    reply = verifyReply;
                } else {
                    reply = responder.apply(request);
                }
                if (reply.delayMillis() > 0) {
                    try {
                        Thread.sleep(reply.delayMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                if (reply.status() == 204) {
                    exchange.sendResponseHeaders(204, -1);
                } else {
                    exchange.sendResponseHeaders(reply.status(), bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            }
        });
        server.start();
    }

    URL base(String api) throws IOException {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/" + api + "/v1/").toURL();
    }

    String host() {
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    List<Request> calls(String path) {
        return requests.stream().filter(request -> request.path().endsWith(path)).toList();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
