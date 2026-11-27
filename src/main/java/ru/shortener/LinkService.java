package ru.shortener;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import ru.shortener.State.Link;
import ru.shortener.State.Notice;
import ru.shortener.State.Reason;

final class LinkService {
    static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9_-]{8}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final LinkStore store;
    private final Clock clock;
    private final Duration ttl;
    private final int maxLimit;
    private final Supplier<String> codeGenerator;
    private State state;

    LinkService(LinkStore store, Clock clock, Duration ttl, int maxLimit) throws IOException {
        this(store, clock, ttl, maxLimit, LinkService::randomCode);
    }

    LinkService(LinkStore store, Clock clock, Duration ttl, int maxLimit, Supplier<String> codeGenerator)
            throws IOException {
        this.store = store;
        this.clock = clock;
        this.ttl = ttl;
        this.maxLimit = maxLimit;
        this.codeGenerator = codeGenerator;
        state = store.load();
    }

    synchronized Link create(UUID owner, String target, int limit) throws IOException {
        String validTarget = validateTarget(target);
        validateLimit(limit);
        Instant now = checkedTime();
        State next = state.copy();
        if (owner == null) {
            do {
                owner = UUID.randomUUID();
            } while (!next.users().add(owner));
        } else {
            requireUser(owner);
        }

        String code;
        do {
            code = codeGenerator.get();
        } while (!next.usedCodes().add(code));

        Link link = new Link(code, owner, validTarget, limit, 0, now.plus(ttl).toEpochMilli());
        next.links().put(code, link);
        commit(next);
        return link;
    }

    synchronized void requireUser(UUID owner) {
        if (owner == null || !state.users().contains(owner)) {
            throw new IllegalArgumentException("Выберите свой профиль командой user <UUID> или создайте ссылку.");
        }
    }

    synchronized List<Link> list(UUID owner) throws IOException {
        requireUser(owner);
        checkedTime();
        return state.links().values().stream().filter(link -> link.owner().equals(owner)).toList();
    }

    synchronized List<Notice> notices(UUID owner) throws IOException {
        requireUser(owner);
        checkedTime();
        return state.notices().stream().filter(notice -> notice.owner().equals(owner)).toList();
    }

    synchronized void editTarget(UUID owner, String code, String target) throws IOException {
        String validTarget = validateTarget(target);
        Link link = ownedLink(owner, code);
        State next = state.copy();
        next.links().put(code, new Link(code, owner, validTarget, link.limit(), link.visits(), link.expiresAt()));
        commit(next);
    }

    synchronized void editLimit(UUID owner, String code, int limit) throws IOException {
        validateLimit(limit);
        Link link = ownedLink(owner, code);
        if (limit < link.visits()) {
            throw new IllegalArgumentException("Новый лимит должен быть не меньше числа уже учтённых переходов.");
        }

        Link updated = new Link(code, owner, link.target(), limit, link.visits(), link.expiresAt());
        State next = state.copy();
        next.links().put(code, updated);
        if (!link.exhausted() && updated.exhausted()) {
            addNotice(next, updated, Reason.LIMIT, clock.instant());
        }
        commit(next);
    }

    synchronized void delete(UUID owner, String code) throws IOException {
        ownedLink(owner, code);
        State next = state.copy();
        next.links().remove(code);
        commit(next);
    }

    synchronized void checkAvailable(String code) throws IOException {
        checkedTime();
        availableLink(code);
    }

    synchronized URI follow(String code) throws IOException {
        Instant now = checkedTime();
        Link link = availableLink(code);
        Link updated = new Link(code, link.owner(), link.target(), link.limit(), link.visits() + 1, link.expiresAt());
        State next = state.copy();
        next.links().put(code, updated);
        if (updated.exhausted()) {
            addNotice(next, updated, Reason.LIMIT, now);
        }
        commit(next);
        return URI.create(link.target());
    }

    synchronized void removeExpired() throws IOException {
        checkedTime();
    }

    private Instant checkedTime() throws IOException {
        Instant now = clock.instant();
        List<Link> expired = state.links().values().stream()
                .filter(link -> link.expiresAt() <= now.toEpochMilli())
                .toList();
        if (!expired.isEmpty()) {
            State next = state.copy();
            for (Link link : expired) {
                next.links().remove(link.code());
                addNotice(next, link, Reason.EXPIRED, now);
            }
            commit(next);
        }
        return now;
    }

    private Link ownedLink(UUID owner, String code) throws IOException {
        requireUser(owner);
        checkedTime();
        Link link = state.links().get(code);
        if (link == null || !link.owner().equals(owner)) {
            throw new LinkException("Ссылка отсутствует в вашем профиле.", false);
        }
        return link;
    }

    private Link availableLink(String code) {
        Link link = state.links().get(code);
        if (link == null) {
            boolean expired = state.notices().stream()
                    .anyMatch(notice -> notice.code().equals(code) && notice.reason() == Reason.EXPIRED);
            if (expired) {
                throw unavailable(Reason.EXPIRED);
            }
            throw new LinkException("Короткая ссылка не найдена.", false);
        }
        if (link.exhausted()) {
            throw unavailable(Reason.LIMIT);
        }
        return link;
    }

    private static LinkException unavailable(Reason reason) {
        return new LinkException("Ссылка недоступна: " + reason.message() + ".", true);
    }

    private static void addNotice(State next, Link link, Reason reason, Instant now) {
        next.notices().add(new Notice(link.owner(), link.code(), reason, now.toEpochMilli()));
    }

    private void commit(State next) throws IOException {
        store.save(next);
        state = next;
    }

    private void validateLimit(int limit) {
        if (limit < 1 || limit > maxLimit) {
            throw new IllegalArgumentException("Лимит должен быть целым числом от 1 до " + maxLimit + ".");
        }
    }

    private static String validateTarget(String target) {
        try {
            URI uri = new URI(target);
            String scheme = uri.getScheme();
            if (("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65_535) {
                return uri.toASCIIString();
            }
        } catch (URISyntaxException exception) {
            // Для всех неподдерживаемых адресов используется одна подсказка.
        }
        throw new IllegalArgumentException("Введите полный HTTP(S)-адрес, например https://example.com/page.");
    }

    private static String randomCode() {
        byte[] bytes = new byte[6];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
