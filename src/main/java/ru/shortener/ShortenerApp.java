package ru.shortener;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.BindException;
import java.nio.file.Path;
import java.time.Clock;

public final class ShortenerApp {
    private ShortenerApp() {
    }

    public static void main(String[] args) {
        if (args.length == 1 && "--help".equals(args[0])) {
            System.out.println("Запуск: java -jar target/java-link-shortener.jar [путь-к-shortener.properties]");
            return;
        }
        if (args.length > 1) {
            System.err.println("Передайте только путь к файлу настроек или запустите с --help.");
            System.exit(2);
            return;
        }

        try {
            Path config = Path.of(args.length == 0 ? "shortener.properties" : args[0]);
            start(Settings.load(config));
        } catch (BindException exception) {
            System.err.println("Порт занят. Задайте другой http.port в файле настроек.");
            System.exit(1);
        } catch (IOException | IllegalArgumentException exception) {
            System.err.println("Ошибка запуска: " + exception.getMessage());
            System.exit(1);
        }
    }

    private static void start(Settings settings) throws IOException {
        try (JsonLinkStore store = new JsonLinkStore(settings.storagePath())) {
            LinkService service = new LinkService(store, Clock.systemUTC(), settings.ttl(), settings.maxLimit());
            service.removeExpired();
            try (RedirectServer server = new RedirectServer(service, settings.port())) {
                ConsoleUi console = new ConsoleUi(
                        service, server.baseUri(), settings.defaultLimit(), System.out, ConsoleUi::desktopBrowse);
                try (Maintenance maintenance = new Maintenance(service, console, System.err)) {
                    maintenance.start(settings.cleanupInterval());
                    console.run(new BufferedReader(new InputStreamReader(System.in)));
                }
            }
        }
    }
}
