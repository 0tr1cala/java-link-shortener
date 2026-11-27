package ru.shortener;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

final class JsonLinkStore implements LinkStore, AutoCloseable {
    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Path file;
    private final FileChannel lockChannel;
    private final FileLock lock;

    JsonLinkStore(Path file) throws IOException {
        this.file = file.toAbsolutePath().normalize();
        Files.createDirectories(this.file.getParent());
        Path lockPath = this.file.resolveSibling(this.file.getFileName() + ".lock");
        FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = channel.tryLock();
            if (lock == null) {
                throw new IOException("Хранилище уже используется другим экземпляром.");
            }
            lockChannel = channel;
        } catch (OverlappingFileLockException exception) {
            channel.close();
            throw new IOException("Хранилище уже используется другим экземпляром.", exception);
        } catch (IOException | RuntimeException exception) {
            channel.close();
            throw exception;
        }
    }

    @Override
    public State load() throws IOException {
        if (Files.notExists(file)) {
            return State.empty();
        }
        try {
            State state = mapper.readValue(file.toFile(), State.class);
            if (state == null || state.users() == null || state.usedCodes() == null
                    || state.links() == null || state.notices() == null) {
                throw new IOException("Неполная структура хранилища.");
            }
            return state;
        } catch (IOException exception) {
            throw new IOException("Не удалось прочитать " + file + ". Проверьте файл хранилища.", exception);
        }
    }

    @Override
    public void save(State state) throws IOException {
        Path temporary = Files.createTempFile(file.getParent(), "links-", ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), state);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            lockChannel.close();
        }
    }
}
