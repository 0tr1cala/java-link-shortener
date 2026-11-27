package ru.shortener;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import ru.shortener.State.Link;
import ru.shortener.State.Reason;
import ru.shortener.TestSupport.MutableClock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageAndSettingsTest {
    @TempDir
    Path directory;

    @Test
    void restoresUuidLinkCounterAndEventsAndPersistsExpiration() throws IOException {
        Path database = directory.resolve("links.json");
        var clock = new MutableClock();
        Link link;
        try (JsonLinkStore store = new JsonLinkStore(database)) {
            LinkService service = new LinkService(store, clock, Duration.ofHours(1), 10);
            link = service.create(null, "https://example.com/path", 1);
            service.follow(link.code());
        }
        try (JsonLinkStore store = new JsonLinkStore(database)) {
            LinkService service = new LinkService(store, clock, Duration.ofDays(1), 10);
            assertEquals(1, service.list(link.owner()).get(0).visits());
            assertEquals(Reason.LIMIT, service.notices(link.owner()).get(0).reason());
            assertThrows(LinkException.class, () -> service.follow(link.code()));
            clock.advance(Duration.ofHours(1));
            service.removeExpired();
        }
        try (JsonLinkStore store = new JsonLinkStore(database)) {
            State state = store.load();
            assertTrue(state.users().contains(link.owner()));
            assertTrue(state.links().isEmpty());
            assertEquals(Reason.EXPIRED, state.notices().get(1).reason());
        }
    }

    @Test
    void preventsTwoInstancesFromWritingToSameFile() throws IOException {
        Path database = directory.resolve("links.json");
        try (JsonLinkStore store = new JsonLinkStore(database)) {
            assertTrue(store.load().links().isEmpty());
            assertThrows(IOException.class, () -> {
                try (JsonLinkStore second = new JsonLinkStore(database)) {
                    second.load();
                }
            });
        }
    }

    @Test
    void preservesFileWhenStoredJsonIsInvalid() throws IOException {
        Path database = directory.resolve("links.json");
        Files.writeString(database, "not-json");

        try (JsonLinkStore store = new JsonLinkStore(database)) {
            assertThrows(IOException.class, store::load);
        }

        assertEquals("not-json", Files.readString(database));
    }

    @Test
    void loadsServiceRulesFromSeparateConfigFile() throws IOException {
        Path file = directory.resolve("custom.properties");
        Files.writeString(file, """
                ttl.seconds=3600
                cleanup.interval.seconds=2
                limit.default=3
                limit.max=17
                http.port=9091
                storage.path=subdir/links.json
                """);

        Settings settings = Settings.load(file);

        assertEquals(Duration.ofHours(1), settings.ttl());
        assertEquals(Duration.ofSeconds(2), settings.cleanupInterval());
        assertEquals(3, settings.defaultLimit());
        assertEquals(17, settings.maxLimit());
        assertEquals(9091, settings.port());
        assertEquals(directory.resolve("subdir/links.json"), settings.storagePath());
    }

    @Test
    void rejectsInvalidConfigBeforeStartingService() throws IOException {
        Path file = directory.resolve("invalid.properties");
        Files.writeString(file, """
                ttl.seconds=3600
                cleanup.interval.seconds=1
                limit.default=12
                limit.max=5
                http.port=9091
                storage.path=data/links.json
                """);

        var exception = assertThrows(IllegalArgumentException.class, () -> Settings.load(file));

        assertTrue(exception.getMessage().contains("limit.default"));
    }
}
