package ru.shortener;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

record Settings(Duration ttl, Duration cleanupInterval, int defaultLimit, int maxLimit, int port, Path storagePath) {
    static Settings load(Path path) throws IOException {
        Path config = path.toAbsolutePath().normalize();
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(config)) {
            properties.load(reader);
        }

        int maxLimit = number(properties, "limit.max", Integer.MAX_VALUE);
        return new Settings(
                Duration.ofSeconds(number(properties, "ttl.seconds", Integer.MAX_VALUE)),
                Duration.ofSeconds(number(properties, "cleanup.interval.seconds", Integer.MAX_VALUE)),
                number(properties, "limit.default", maxLimit),
                maxLimit,
                number(properties, "http.port", 65_535),
                config.getParent().resolve(required(properties, "storage.path")).normalize());
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key, "").strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Укажите параметр " + key + " в файле настроек.");
        }
        return value;
    }

    private static int number(Properties properties, String key, int max) {
        String value = required(properties, key);
        try {
            int number = Integer.parseInt(value);
            if (number >= 1 && number <= max) {
                return number;
            }
        } catch (NumberFormatException exception) {
            // Отображается то же сообщение, что и для значения вне диапазона.
        }
        throw new IllegalArgumentException(key + " должен быть целым числом от 1 до " + max + ".");
    }
}
