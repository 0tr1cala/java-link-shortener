package ru.shortener;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

final class TestSupport {
    private TestSupport() {
    }

    static final class MutableClock extends Clock {
        private volatile Instant instant = Instant.parse("2026-01-01T12:00:00Z");

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    static class MemoryStore implements LinkStore {
        volatile State snapshot = State.empty();

        @Override
        public State load() {
            return snapshot;
        }

        @Override
        public void save(State state) throws IOException {
            snapshot = state;
        }
    }
}
