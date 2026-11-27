package ru.shortener;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;

final class RedirectServer implements AutoCloseable {
    private final HttpServer server;

    RedirectServer(LinkService service, int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", exchange -> handle(exchange, service));
        server.start();
    }

    URI baseUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static void handle(HttpExchange exchange, LinkService service) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            if (!exchange.getRequestMethod().equals("GET")) {
                exchange.getResponseHeaders().set("Allow", "GET");
                sendText(exchange, 405, "Для перехода по ссылке используйте GET.");
                return;
            }

            String path = exchange.getRequestURI().getRawPath();
            String code = path != null && path.startsWith("/") ? path.substring(1) : "";
            if (!LinkService.CODE_PATTERN.matcher(code).matches()) {
                sendText(exchange, 404, "Короткая ссылка не найдена.");
                return;
            }

            URI target;
            try {
                target = service.follow(code);
            } catch (LinkException exception) {
                sendText(exchange, exception.gone() ? 410 : 404, exception.getMessage());
                return;
            } catch (IOException exception) {
                sendText(exchange, 503, "Хранилище временно недоступно.");
                return;
            }

            exchange.getResponseHeaders().set("Location", target.toASCIIString());
            exchange.sendResponseHeaders(302, -1);
        }
    }

    private static void sendText(HttpExchange exchange, int status, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
        if (exchange.getRequestMethod().equals("HEAD")) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
