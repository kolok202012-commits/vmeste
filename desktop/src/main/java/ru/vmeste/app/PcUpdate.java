package ru.vmeste.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.zip.*;

/** Обновление программы на Windows: скачать, распаковать, после выхода заменить файлы и запустить. */
final class PcUpdate {
    static int current() {
        try {
            return Integer.parseInt(System.getProperty("vmeste.build", "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Путь к Vmeste.exe; null при запуске не из готовой сборки. */
    static Path program() {
        String path = System.getProperty("jpackage.app-path");
        return path == null ? null : Paths.get(path);
    }

    /** Готовит замену; после этого программу нужно сразу закрыть. */
    static void prepare(Update update) throws Exception {
        Path work = Files.createTempDirectory("vmeste-update"), zip = work.resolve("new.zip");
        update.download(zip.toFile());
        Path out = work.resolve("files");
        unzip(zip, out);
        Path fresh = out.resolve("Vmeste"), program = program(), home = program.getParent();
        if (!Files.exists(fresh.resolve("Vmeste.exe"))) throw new IOException("В архиве нет программы");
        String script = "Wait-Process -Id " + ProcessHandle.current().pid() + " -ErrorAction SilentlyContinue\r\n"
                + "Start-Sleep -Seconds 1\r\n"
                + "Copy-Item -Path (Join-Path " + quote(fresh) + " '*') -Destination " + quote(home)
                + " -Recurse -Force\r\n"
                + "Start-Process " + quote(program) + "\r\n";
        Path file = work.resolve("update.ps1");
        // метка BOM: чтобы PowerShell верно прочитал русские буквы в путях
        Files.write(file, ("\uFEFF" + script).getBytes(StandardCharsets.UTF_8));
        new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden",
                "-File", file.toString()).start();
    }

    private static String quote(Path p) { return "'" + p.toString().replace("'", "''") + "'"; }

    static void unzip(Path zip, Path to) throws IOException {
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                Path target = to.resolve(e.getName().replace('\\', '/')).normalize();
                if (!target.startsWith(to)) throw new IOException("Плохой архив");
                if (e.isDirectory() || e.getName().endsWith("\\")) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
