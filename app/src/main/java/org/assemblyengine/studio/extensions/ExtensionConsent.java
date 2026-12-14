package org.assemblyengine.studio.extensions;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BiPredicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;

/// Remembers both answers per component fingerprint in Studio's per-user configuration, not a site.
/// In-flight decisions are shared across windows, including Swing's nested modal event loop.
final class ExtensionConsent {
  private static final ConcurrentHashMap<Path, CompletableFuture<Boolean>> DECISIONS =
      new ConcurrentHashMap<>();
  private static final Executor IO =
      task -> Thread.ofVirtual().name("studio-extension-consent").start(task);
  private final Path directory;

  ExtensionConsent(Path directory) {
    this.directory = directory.toAbsolutePath().normalize();
  }

  CompletableFuture<Boolean> request(
      String name, String fingerprint, BiPredicate<String, String> prompt) {
    if (!fingerprint.matches("sha256:[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid fingerprint");
    Path file = directory.resolve(fingerprint.substring(7) + ".decision");
    return DECISIONS.compute(
        file,
        (ignored, current) ->
            current == null || current.isDone()
                ? decide(file, name, fingerprint, prompt)
                : current);
  }

  void disable(String fingerprint) {
    if (!fingerprint.matches("sha256:[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid fingerprint");
    Path file = directory.resolve(fingerprint.substring(7) + ".decision");
    write(file, read(file).map(Saved::name).orElse("Name unavailable (older decision)"), false);
    DECISIONS.put(file, CompletableFuture.completedFuture(false));
  }

  record Remembered(String name, String fingerprint, boolean allowed) {}

  private record Saved(String name, boolean allowed) {}

  List<Remembered> remembered() {
    var result = new ArrayList<Remembered>();
    if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
    try (var files = Files.newDirectoryStream(directory, "*.decision")) {
      for (Path file : files) {
        String filename = file.getFileName().toString();
        if (!filename.matches("[0-9a-f]{64}\\.decision")) continue;
        read(file)
            .ifPresent(saved ->
                result.add(
                    new Remembered(
                        saved.name(), "sha256:" + filename.substring(0, 64), saved.allowed())));
      }
    } catch (IOException failure) {
      throw new UncheckedIOException("Cannot list extension decisions", failure);
    }
    result.sort(Comparator.comparing(Remembered::name).thenComparing(Remembered::fingerprint));
    return List.copyOf(result);
  }

  void forget(String fingerprint) {
    if (!fingerprint.matches("sha256:[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid fingerprint");
    Path file = directory.resolve(fingerprint.substring(7) + ".decision");
    DECISIONS.compute(
        file,
        (ignored, pending) -> {
          if (pending != null && !pending.isDone())
            throw new IllegalStateException("Wait for the extension's pending load decision.");
          try {
            Files.deleteIfExists(file);
          } catch (IOException failure) {
            throw new UncheckedIOException("Cannot forget extension decision", failure);
          }
          return null;
        });
  }

  private static CompletableFuture<Boolean> decide(
      Path file, String name, String fingerprint, BiPredicate<String, String> prompt) {
    CompletableFuture<Boolean> answer = new CompletableFuture<>();
    CompletableFuture.supplyAsync(
            () -> {
              var saved = read(file);
              if (saved.isPresent() && !saved.get().name().equals(name))
                write(file, name, saved.get().allowed());
              return saved;
            },
            IO)
        .whenComplete((saved, failure) -> {
          if (failure != null) {
            answer.completeExceptionally(failure);
          } else if (saved.isPresent()) {
            answer.complete(saved.get().allowed());
          } else {
            SwingUtilities.invokeLater(() -> {
              final boolean allowed;
              try {
                allowed = prompt.test(name, fingerprint);
              } catch (RuntimeException | LinkageError problem) {
                answer.completeExceptionally(problem);
                return;
              }
              CompletableFuture.runAsync(() -> write(file, name, allowed), IO)
                  .whenComplete((unused, writeFailure) -> {
                    if (writeFailure == null) answer.complete(allowed);
                    else answer.completeExceptionally(writeFailure);
                  });
            });
          }
        });
    return answer;
  }

  private static Optional<Saved> read(Path file) {
    try {
      if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 4096) {
        throw new IOException("Invalid extension consent file");
      }
      String text = Files.readString(file, StandardCharsets.UTF_8).strip();
      if (text.equals("allowed") || text.equals("declined"))
        return Optional.of(new Saved("Name unavailable (older decision)", text.equals("allowed")));
      Object value = Json.parse(text);
      if (!(value instanceof Map<?, ?> record)
          || !(record.get("name") instanceof String name)
          || name.isBlank()
          || !(record.get("allowed") instanceof Boolean allowed))
        throw new IOException("Invalid extension consent decision");
      return Optional.of(new Saved(name, allowed));
    } catch (IOException failure) {
      throw new UncheckedIOException(
          "Cannot read extension consent: " + failure.getMessage(), failure);
    }
  }

  private static void write(Path file, String name, boolean allowed) {
    try {
      Files.createDirectories(file.getParent());
      Path temporary = Files.createTempFile(file.getParent(), "consent-", ".tmp");
      try {
        Files.writeString(
            temporary,
            Json.encode(Map.of("name", name, "allowed", allowed)) + "\n",
            StandardCharsets.UTF_8);
        Files.move(
            temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temporary);
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(
          "Cannot remember extension consent: " + failure.getMessage(), failure);
    }
  }
}
