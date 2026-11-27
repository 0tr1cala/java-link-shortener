package ru.shortener;

final class LinkException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final boolean gone;

    LinkException(String message, boolean gone) {
        super(message);
        this.gone = gone;
    }

    boolean gone() {
        return gone;
    }
}
