package ru.shortener;

import java.io.IOException;

interface LinkStore {
    State load() throws IOException;

    void save(State state) throws IOException;
}
