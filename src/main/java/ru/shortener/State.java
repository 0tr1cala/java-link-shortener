package ru.shortener;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

record State(Set<UUID> users, Set<String> usedCodes, Map<String, Link> links, List<Notice> notices) {
    static State empty() {
        return new State(new LinkedHashSet<>(), new LinkedHashSet<>(), new LinkedHashMap<>(), new ArrayList<>());
    }

    State copy() {
        return new State(new LinkedHashSet<>(users), new LinkedHashSet<>(usedCodes),
                new LinkedHashMap<>(links), new ArrayList<>(notices));
    }

    record Link(String code, UUID owner, String target, int limit, int visits, long expiresAt) {
        boolean exhausted() {
            return visits >= limit;
        }
    }

    record Notice(UUID owner, String code, Reason reason, long timestamp) {
    }

    enum Reason {
        LIMIT("исчерпан лимит переходов"),
        EXPIRED("истёк срок действия");

        private final String message;

        Reason(String message) {
            this.message = message;
        }

        String message() {
            return message;
        }
    }
}
