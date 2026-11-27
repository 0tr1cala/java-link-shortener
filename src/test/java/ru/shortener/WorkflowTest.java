package ru.shortener;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import ru.shortener.State.Link;
import ru.shortener.TestSupport.MemoryStore;
import ru.shortener.TestSupport.MutableClock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowTest {
    private static final URI BASE_URI = URI.create("http://127.0.0.1:8080/");
    private static final String TARGET = "https://example.com/long/path?number=3#anchor";
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3)).build();
    private MutableClock clock;
    private LinkService service;

    @BeforeEach
    void setUp() throws IOException {
        clock = new MutableClock();
        service = new LinkService(new MemoryStore(), clock, Duration.ofHours(1), 10);
    }

    @Test
    void shortUrlRespondsWithTargetThenGoneWithoutCaching() throws Exception {
        Link link = service.create(null, TARGET, 1);
        try (RedirectServer server = new RedirectServer(service, 0)) {
            URI uri = server.baseUri().resolve(link.code());
            HttpResponse<String> redirect = request("GET", uri);
            HttpResponse<String> blocked = request("GET", uri);

            assertEquals(302, redirect.statusCode());
            assertEquals(TARGET, redirect.headers().firstValue("Location").orElseThrow());
            assertEquals("no-store", redirect.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals(410, blocked.statusCode());
            assertTrue(blocked.body().contains("исчерпан лимит"));
        }
    }

    @Test
    void expiredUrlIsGoneAndUnknownCodeIsNotFound() throws Exception {
        Link link = service.create(null, TARGET, 1);
        clock.advance(Duration.ofHours(1));
        try (RedirectServer server = new RedirectServer(service, 0)) {
            HttpResponse<String> expired = request("GET", server.baseUri().resolve(link.code()));
            HttpResponse<String> missing = request("GET", server.baseUri().resolve("not-valid/code"));

            assertEquals(410, expired.statusCode());
            assertTrue(expired.body().contains("истёк срок"));
            assertEquals(404, missing.statusCode());
            assertTrue(service.list(link.owner()).isEmpty());
        }
    }

    @Test
    void httpHeadAndPostDoNotConsumeVisits() throws Exception {
        Link link = service.create(null, TARGET, 1);
        try (RedirectServer server = new RedirectServer(service, 0)) {
            URI uri = server.baseUri().resolve(link.code());
            HttpResponse<String> head = request("HEAD", uri);
            HttpResponse<String> post = request("POST", uri);

            assertEquals(405, head.statusCode());
            assertEquals("", head.body());
            assertEquals("GET", post.headers().firstValue("Allow").orElseThrow());
            assertEquals(405, post.statusCode());
            assertEquals(0, service.list(link.owner()).get(0).visits());
            assertEquals(302, request("GET", uri).statusCode());
        }
    }

    @Test
    void pastedShortUrlLaunchesBrowserAndHttpRedirectsToOriginal() throws Exception {
        Link link = service.create(null, TARGET, 1);
        var launched = new AtomicReference<URI>();
        try (RedirectServer server = new RedirectServer(service, 0)) {
            URI uri = server.baseUri().resolve(link.code());
            ConsoleUi console = new ConsoleUi(service, server.baseUri(), 2, System.out, launched::set);

            run(console, uri + "\nexit\n");

            assertEquals(uri, launched.get());
            assertEquals(0, service.list(link.owner()).get(0).visits());
            HttpResponse<String> redirect = request("GET", launched.get());
            assertEquals(302, redirect.statusCode());
            assertEquals(TARGET, redirect.headers().firstValue("Location").orElseThrow());
        }
    }

    @Test
    void consoleSwitchesProfilesAndRejectsChangesToSomeoneElsesLink() throws IOException {
        Link link = service.create(null, TARGET, 2);
        var buffer = new ByteArrayOutputStream();
        var out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        ConsoleUi console = new ConsoleUi(service, BASE_URI, 3, out, uri -> { });

        run(console, "user " + link.owner() + "\nlist\nnew-user\ncreate https://example.org\n"
                + "limit " + link.code() + " 1\nuser " + link.owner() + "\nexit\n");

        String output = buffer.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains(BASE_URI.resolve(link.code()).toString()));
        assertTrue(output.contains("Ссылка отсутствует в вашем профиле."));
        assertTrue(output.contains("Лимит: 3."));
        assertEquals(2, service.list(link.owner()).get(0).limit());
    }

    @Test
    void browserErrorShowsManualLinkWithoutConsumingVisit() throws IOException {
        Link link = service.create(null, TARGET, 1);
        var buffer = new ByteArrayOutputStream();
        var out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        ConsoleUi console = new ConsoleUi(service, BASE_URI, 3, out, uri -> {
            throw new IOException("no desktop");
        });

        run(console, "open " + link.code() + "\nexit\n");

        assertTrue(buffer.toString(StandardCharsets.UTF_8).contains("Откройте вручную " + BASE_URI.resolve(link.code())));
        assertEquals(0, service.list(link.owner()).get(0).visits());
    }

    @Test
    void scheduledCleanupRemovesLinkAndNotifiesActiveOwnerWithoutConsoleInput() throws Exception {
        var removed = new CountDownLatch(1);
        var store = new MemoryStore() {
            @Override
            public void save(State state) throws IOException {
                super.save(state);
                if (state.links().isEmpty() && !state.notices().isEmpty()) {
                    removed.countDown();
                }
            }
        };
        service = new LinkService(store, clock, Duration.ofSeconds(1), 10);
        Link link = service.create(null, TARGET, 5);
        var buffer = new ByteArrayOutputStream();
        var out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        ConsoleUi console = new ConsoleUi(service, BASE_URI, 3, out, uri -> { });
        run(console, "user " + link.owner() + "\nexit\n");
        clock.advance(Duration.ofSeconds(1));

        try (Maintenance maintenance = new Maintenance(service, console, out)) {
            maintenance.start(Duration.ofMillis(10));
            assertTrue(removed.await(3, TimeUnit.SECONDS));
        }

        assertFalse(store.snapshot.links().containsKey(link.code()));
        assertTrue(buffer.toString(StandardCharsets.UTF_8).contains("истёк срок действия"));
    }

    private static void run(ConsoleUi console, String input) throws IOException {
        console.run(new BufferedReader(new StringReader(input)));
    }

    private static HttpResponse<String> request(String method, URI uri) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
