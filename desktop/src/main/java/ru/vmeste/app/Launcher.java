package ru.vmeste.app;

/** Отдельный вход: так JavaFX запускается из обычного jar. */
public final class Launcher {
    public static void main(String[] args) {
        javafx.application.Application.launch(App.class, args);
    }
}
