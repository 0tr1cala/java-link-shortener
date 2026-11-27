package ru.shortener;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import ru.shortener.State.Link;
import ru.shortener.State.Reason;
import ru.shortener.TestSupport.MemoryStore;
import ru.shortener.TestSupport.MutableClock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinkServiceTest {
    private static final String TARGET = "https://example.com/article?part=1#notes";
    private MutableClock clock;
    private MemoryStore store;
    private LinkService service;

    @BeforeEach
    void setUp() throws IOException {
        clock = new MutableClock();
        store = new MemoryStore();
        service = new LinkService(store, clock, Duration.ofHours(1), 100);
    }

    @Test
    void sameTargetHasUniqueCodesAndOwnersHaveSeparateLists() throws IOException {
        Link first = service.create(null, TARGET, 2);
        Link anotherUser = service.create(null, TARGET, 3);
        Link anotherLink = service.create(first.owner(), TARGET, 4);

        assertNotEquals(first.owner(), anotherUser.owner());
        assertEquals(first.owner(), anotherLink.owner());
        assertEquals(3, java.util.Set.of(first.code(), anotherUser.code(), anotherLink.code()).size());
        assertTrue(LinkService.CODE_PATTERN.matcher(first.code()).matches());
        assertEquals(List.of(first, anotherLink), service.list(first.owner()));
        assertEquals(List.of(anotherUser), service.list(anotherUser.owner()));
    }

    @Test
    void neverReusesCodeEvenAfterOwnerDeletesIt() throws IOException {
        var codes = new ArrayDeque<>(List.of("code0001", "code0001", "code0002"));
        service = new LinkService(store, clock, Duration.ofHours(1), 100, codes::remove);
        Link first = service.create(null, TARGET, 1);
        service.delete(first.owner(), first.code());

        Link replacement = service.create(first.owner(), TARGET, 1);

        assertEquals("code0002", replacement.code());
        assertFalse(assertThrows(LinkException.class, () -> service.follow(first.code())).gone());
    }

    @Test
    void lastAllowedVisitWorksAndNextVisitIsBlockedWithOneNotice() throws IOException {
        Link link = service.create(null, TARGET, 2);

        service.checkAvailable(link.code());
        assertEquals(0, service.list(link.owner()).get(0).visits());
        assertEquals(URI.create(TARGET), service.follow(link.code()));
        assertEquals(URI.create(TARGET), service.follow(link.code()));
        assertTrue(assertThrows(LinkException.class, () -> service.follow(link.code())).gone());
        assertThrows(LinkException.class, () -> service.follow(link.code()));
        assertEquals(2, service.list(link.owner()).get(0).visits());
        assertEquals(List.of(Reason.LIMIT), service.notices(link.owner()).stream().map(State.Notice::reason).toList());
    }

    @Test
    void expiresAtExactOneHourBoundaryAndRemovesTargetFromStorage() throws IOException {
        Link link = service.create(null, TARGET, 3);
        clock.advance(Duration.ofHours(1).minusMillis(1));
        service.checkAvailable(link.code());

        clock.advance(Duration.ofMillis(1));
        service.removeExpired();
        service.removeExpired();

        assertFalse(store.snapshot.links().containsKey(link.code()));
        assertEquals(List.of(), service.list(link.owner()));
        assertTrue(assertThrows(LinkException.class, () -> service.follow(link.code())).gone());
        assertEquals(List.of(Reason.EXPIRED), service.notices(link.owner()).stream().map(State.Notice::reason).toList());
    }

    @Test
    void expirationUsesConfiguredDayEvenForExhaustedLink() throws IOException {
        service = new LinkService(store, clock, Duration.ofDays(1), 100);
        Link link = service.create(null, TARGET, 1);
        service.follow(link.code());
        clock.advance(Duration.ofHours(23));
        assertEquals(1, service.list(link.owner()).size());
        clock.advance(Duration.ofHours(1));

        assertEquals(List.of(), service.list(link.owner()));
        assertEquals(List.of(Reason.LIMIT, Reason.EXPIRED),
                service.notices(link.owner()).stream().map(State.Notice::reason).toList());
    }

    @Test
    void onlyOwnerCanEditTargetChangeLimitOrDelete() throws IOException {
        Link link = service.create(null, TARGET, 3);
        UUID other = service.create(null, TARGET, 1).owner();

        assertThrows(LinkException.class, () -> service.editTarget(other, link.code(), "https://example.org/new"));
        assertThrows(LinkException.class, () -> service.editLimit(other, link.code(), 1));
        assertThrows(LinkException.class, () -> service.delete(other, link.code()));
        assertEquals(List.of(link), service.list(link.owner()));
        service.editTarget(link.owner(), link.code(), "https://example.org/new");
        assertEquals(URI.create("https://example.org/new"), service.follow(link.code()));
        service.delete(link.owner(), link.code());
        assertThrows(LinkException.class, () -> service.follow(link.code()));
    }

    @Test
    void raisingLimitReopensExhaustedLinkWithoutResettingTimeOrCounter() throws IOException {
        Link link = service.create(null, TARGET, 1);
        service.follow(link.code());
        assertThrows(LinkException.class, () -> service.checkAvailable(link.code()));

        service.editLimit(link.owner(), link.code(), 2);
        service.checkAvailable(link.code());
        Link updated = service.list(link.owner()).get(0);
        assertEquals(1, updated.visits());
        assertEquals(link.expiresAt(), updated.expiresAt());
        service.follow(link.code());

        assertEquals(2, service.notices(link.owner()).size());
    }

    @Test
    void loweringLimitToCurrentCountBlocksAndNotifiesOnce() throws IOException {
        Link link = service.create(null, TARGET, 4);
        service.follow(link.code());
        service.follow(link.code());

        assertThrows(IllegalArgumentException.class, () -> service.editLimit(link.owner(), link.code(), 1));
        service.editLimit(link.owner(), link.code(), 2);
        service.editLimit(link.owner(), link.code(), 2);

        assertThrows(LinkException.class, () -> service.follow(link.code()));
        assertEquals(1, service.notices(link.owner()).size());
    }

    @Test
    void rejectsInvalidAddressesAndLimitsBeforeCreatingUsers() {
        for (String target : List.of("example.com", "//example.com", "file:///tmp/a", "https:example.com",
                "https://user@example.com", "https://example.com:0", "https://example.com:65536", "https://x/a b")) {
            assertThrows(IllegalArgumentException.class, () -> service.create(null, target, 1), target);
        }
        assertThrows(IllegalArgumentException.class, () -> service.create(null, TARGET, 0));
        assertThrows(IllegalArgumentException.class, () -> service.create(null, TARGET, 101));
        assertTrue(store.snapshot.users().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.create(UUID.randomUUID(), TARGET, 1));
    }

    @Test
    void parallelAttemptsNeverExceedLimit() throws Exception {
        Link link = service.create(null, TARGET, 5);
        ExecutorService threads = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Boolean>> attempts = new ArrayList<>();
            for (int counter = 0; counter < 24; counter++) {
                attempts.add(() -> {
                    try {
                        service.follow(link.code());
                        return true;
                    } catch (LinkException exception) {
                        assertTrue(exception.gone());
                        return false;
                    }
                });
            }
            int allowed = 0;
            for (Future<Boolean> result : threads.invokeAll(attempts)) {
                if (result.get()) {
                    allowed++;
                }
            }
            assertEquals(5, allowed);
            assertEquals(5, service.list(link.owner()).get(0).visits());
            assertEquals(1, service.notices(link.owner()).size());
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    void failedSaveDoesNotCountTransitionOrNotify() throws IOException {
        var failingStore = new MemoryStore() {
            @Override
            public void save(State state) throws IOException {
                if (!snapshot.links().isEmpty()) {
                    throw new IOException("disk write unavailable");
                }
                super.save(state);
            }
        };
        service = new LinkService(failingStore, clock, Duration.ofDays(1), 10);
        Link link = service.create(null, TARGET, 1);

        assertThrows(IOException.class, () -> service.follow(link.code()));
        assertEquals(0, service.list(link.owner()).get(0).visits());
        assertTrue(service.notices(link.owner()).isEmpty());
    }

    @Test
    void noticesAreOnlyVisibleToTheOwner() throws IOException {
        Link link = service.create(null, TARGET, 1);
        Link other = service.create(null, TARGET, 1);
        service.follow(link.code());

        assertEquals(1, service.notices(link.owner()).size());
        assertTrue(service.notices(other.owner()).isEmpty());
    }
}
