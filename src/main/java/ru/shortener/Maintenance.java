package ru.shortener;

import java.io.IOException;
import java.io.PrintStream;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

final class Maintenance implements AutoCloseable {
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final LinkService service;
    private final ConsoleUi console;
    private final PrintStream error;

    Maintenance(LinkService service, ConsoleUi console, PrintStream error) {
        this.service = service;
        this.console = console;
        this.error = error;
    }

    void start(Duration interval) {
        scheduler.scheduleWithFixedDelay(this::cleanup, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void cleanup() {
        try {
            service.removeExpired();
            console.showNewNotices();
        } catch (IOException exception) {
            error.println("Ошибка фоновой очистки: " + exception.getMessage());
        }
    }

    @Override
    public void close() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException exception) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
