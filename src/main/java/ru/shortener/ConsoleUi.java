package ru.shortener;

import java.awt.Desktop;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import ru.shortener.State.Link;
import ru.shortener.State.Notice;

final class ConsoleUi {
    private static final String HELP = """
            create <URL> [лимит]     Сократить HTTP(S)-адрес
            user [UUID]             Показать UUID или выбрать существующий профиль
            new-user                Начать работу с новым профилем
            list                    Показать ссылки выбранного профиля
            open <ссылка|код>       Открыть ссылку в браузере. Можно просто вставить её
            edit <ссылка|код> <URL> Изменить адрес назначения
            limit <ссылка|код> <N>  Изменить общий лимит переходов
            delete <ссылка|код>     Удалить свою ссылку
            notifications           Показать историю уведомлений
            help                    Показать команды
            exit                    Завершить работу
            """;

    @FunctionalInterface
    interface Browser {
        void open(URI uri) throws IOException;
    }

    private final LinkService service;
    private final URI baseUri;
    private final int defaultLimit;
    private final PrintStream output;
    private final Browser browser;
    private final Map<UUID, Integer> displayedNotices = new HashMap<>();
    private volatile UUID owner;

    ConsoleUi(LinkService service, URI baseUri, int defaultLimit, PrintStream output, Browser browser) {
        this.service = service;
        this.baseUri = baseUri;
        this.defaultLimit = defaultLimit;
        this.output = output;
        this.browser = browser;
    }

    static void desktopBrowse(URI uri) throws IOException {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            throw new IOException("На этой системе запуск браузера из Java недоступен.");
        }
        Desktop.getDesktop().browse(uri);
    }

    void run(BufferedReader input) throws IOException {
        output.println("Сервис коротких ссылок " + baseUri);
        output.println("Введите help для списка команд или create https://example.com 2 для первой ссылки.");
        while (true) {
            output.print("> ");
            output.flush();
            String line = input.readLine();
            if (line == null || !execute(line.strip())) {
                return;
            }
        }
    }

    private boolean execute(String line) {
        if (line.isEmpty()) {
            return true;
        }
        String[] args = line.split("\\s+");
        try {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "help" -> output.print(HELP);
                case "exit" -> {
                    requireArguments(args, 1, "exit");
                    return false;
                }
                case "create" -> create(args);
                case "user" -> user(args);
                case "new-user" -> {
                    requireArguments(args, 1, "new-user");
                    selectUser(null);
                    output.println("UUID нового профиля появится после создания первой ссылки.");
                }
                case "list" -> {
                    requireArguments(args, 1, "list");
                    list();
                }
                case "notifications" -> {
                    requireArguments(args, 1, "notifications");
                    notifications();
                }
                case "open" -> {
                    requireArguments(args, 2, "open <ссылка|код>");
                    open(args[1]);
                }
                case "edit" -> {
                    requireArguments(args, 3, "edit <ссылка|код> <URL>");
                    service.editTarget(owner, codeOf(args[1]), args[2]);
                    output.println("Адрес назначения обновлён.");
                }
                case "limit" -> {
                    requireArguments(args, 3, "limit <ссылка|код> <N>");
                    service.editLimit(owner, codeOf(args[1]), parseLimit(args[2]));
                    output.println("Лимит обновлён.");
                }
                case "delete" -> {
                    requireArguments(args, 2, "delete <ссылка|код>");
                    service.delete(owner, codeOf(args[1]));
                    output.println("Ссылка удалена.");
                }
                default -> {
                    if (args.length != 1 || !(line.startsWith(baseUri.toString())
                            || LinkService.CODE_PATTERN.matcher(line).matches())) {
                        throw new IllegalArgumentException("Команда не распознана. Введите help.");
                    }
                    open(line);
                }
            }
            showNewNotices();
        } catch (IllegalArgumentException | LinkException exception) {
            output.println("Ошибка: " + exception.getMessage());
        } catch (IOException exception) {
            output.println("Ошибка при работе с хранилищем: " + exception.getMessage());
        }
        return true;
    }

    private void create(String[] args) throws IOException {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("Использование: create <URL> [лимит]");
        }
        int limit = args.length == 3 ? parseLimit(args[2]) : defaultLimit;
        Link link = service.create(owner, args[1], limit);
        if (owner == null) {
            output.println("Ваш UUID: " + link.owner() + ". Сохраните его для следующего сеанса.");
            selectUser(link.owner());
        }
        output.println("Короткая ссылка: " + baseUri.resolve(link.code()));
        output.println("Лимит: " + link.limit() + ". Действует до " + Instant.ofEpochMilli(link.expiresAt()) + ".");
    }

    private void user(String[] args) {
        if (args.length == 2) {
            UUID existingOwner;
            try {
                existingOwner = UUID.fromString(args[1]);
                if (!existingOwner.toString().equalsIgnoreCase(args[1])) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("Введите UUID целиком.");
            }
            service.requireUser(existingOwner);
            selectUser(existingOwner);
        } else {
            requireArguments(args, 1, "user [UUID]");
        }
        output.println(owner == null ? "Профиль ещё не выбран. Введите create или user <UUID>." : "Ваш UUID: " + owner);
    }

    private synchronized void selectUser(UUID selectedOwner) {
        owner = selectedOwner;
    }

    private void open(String input) throws IOException {
        String code = codeOf(input);
        service.checkAvailable(code);
        URI uri = baseUri.resolve(code);
        try {
            browser.open(uri);
        } catch (IOException | UnsupportedOperationException | SecurityException exception) {
            output.println("Не удалось запустить браузер. Откройте вручную " + uri);
        }
    }

    private String codeOf(String input) {
        String prefix = baseUri.toString();
        String code = input.startsWith(prefix) ? input.substring(prefix.length()) : input;
        if (!LinkService.CODE_PATTERN.matcher(code).matches()) {
            throw new IllegalArgumentException("Введите короткую ссылку этого сервиса или её восьмисимвольный код.");
        }
        return code;
    }

    private void list() throws IOException {
        List<Link> links = service.list(owner);
        if (links.isEmpty()) {
            output.println("У профиля пока нет ссылок.");
        }
        for (Link link : links) {
            String status = link.exhausted() ? "лимит исчерпан" : "активна";
            output.printf("%s → %s | %d/%d | %s | до %s%n",
                    baseUri.resolve(link.code()), link.target(), link.visits(), link.limit(), status,
                    Instant.ofEpochMilli(link.expiresAt()));
        }
    }

    synchronized void showNewNotices() throws IOException {
        if (owner != null) {
            List<Notice> notices = service.notices(owner);
            int shown = displayedNotices.getOrDefault(owner, 0);
            for (int index = shown; index < notices.size(); index++) {
                printNotice(notices.get(index));
            }
            displayedNotices.put(owner, notices.size());
        }
    }

    private synchronized void notifications() throws IOException {
        List<Notice> notices = service.notices(owner);
        if (notices.isEmpty()) {
            output.println("Уведомлений пока нет.");
        }
        notices.forEach(this::printNotice);
        displayedNotices.put(owner, notices.size());
    }

    private void printNotice(Notice notice) {
        output.printf("Уведомление [%s] %s — %s.%n",
                Instant.ofEpochMilli(notice.timestamp()), baseUri.resolve(notice.code()), notice.reason().message());
    }

    private static int parseLimit(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Лимит должен быть целым числом.");
        }
    }

    private static void requireArguments(String[] args, int count, String usage) {
        if (args.length != count) {
            throw new IllegalArgumentException("Использование: " + usage);
        }
    }
}
