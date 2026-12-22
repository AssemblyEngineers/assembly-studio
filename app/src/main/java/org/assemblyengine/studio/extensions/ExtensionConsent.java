package org.assemblyengine.studio.extensions;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.json.Json;

/// Owns saved permissions and in-flight load decisions across sites using the same preferences.
final class ExtensionConsent {
  private static final String UNKNOWN_NAME = "Name unavailable (older decision)";
  private static final ConcurrentHashMap<Path, Permission> PERMISSIONS = new ConcurrentHashMap<>();
  private static final Executor IO =
      task -> Thread.ofVirtual().name("studio-extension-consent").start(task);
  private final Path directory;
  private final Executor io;

  ExtensionConsent(Path directory) {
    this(directory, IO);
  }

  ExtensionConsent(Path directory, Executor io) {
    this.directory = directory.toAbsolutePath().normalize();
    this.io = io;
  }

  LoadDecision request(String name, String fingerprint, BiPredicate<String, String> prompt) {
    return request(name, fingerprint, prompt, SwingUtilities::invokeLater);
  }

  /// `asker` runs a question this request raises, on the EDT. A request that joins one already
  /// pending raises none.
  LoadDecision request(
      String name, String fingerprint, BiPredicate<String, String> prompt, Executor asker) {
    return permission(fingerprint).request(new Question(name, fingerprint, prompt, asker), io);
  }

  CompletableFuture<Void> disable(String fingerprint) {
    return change(fingerprint, Change.DISABLE);
  }

  CompletableFuture<Void> forget(String fingerprint) {
    return change(fingerprint, Change.FORGET);
  }

  private CompletableFuture<Void> change(String fingerprint, Change change) {
    try {
      return permission(fingerprint).change(change, io);
    } catch (RuntimeException failure) {
      return CompletableFuture.failedFuture(failure);
    }
  }

  private Permission permission(String fingerprint) {
    if (!fingerprint.matches("sha256:[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid fingerprint");
    Path file = directory.resolve(fingerprint.substring(7) + ".decision");
    return PERMISSIONS.computeIfAbsent(file, Permission::new);
  }

  record Remembered(String name, String fingerprint, boolean allowed) {}

  private record Saved(String name, boolean allowed) {}

  private record Question(
      String name, String fingerprint, BiPredicate<String, String> prompt, Executor asker) {
    boolean ask() {
      return prompt.test(name, fingerprint);
    }
  }

  private enum Change {
    DISABLE,
    FORGET;

    void apply(Path file) {
      switch (this) {
        case DISABLE -> write(file, read(file).map(Saved::name).orElse(UNKNOWN_NAME), false);
        case FORGET -> {
          try {
            Files.deleteIfExists(file);
          } catch (IOException failure) {
            throw new UncheckedIOException("Cannot forget extension decision", failure);
          }
        }
      }
    }
  }

  static final class LoadDecision {
    private final Permission permission;
    private final long revision;
    private final CompletableFuture<Boolean> answer = new CompletableFuture<>();
    private final CompletableFuture<Void> lookedUp = new CompletableFuture<>();

    private LoadDecision(Permission permission, long revision) {
      this.permission = permission;
      this.revision = revision;
      answer.whenComplete((allowed, failure) -> lookedUp.complete(null));
    }

    /// Completes once the saved answer has been looked up and any question it leaves open is with
    /// its asker, without waiting for the reply.
    CompletableFuture<Void> lookedUp() {
      return lookedUp.copy();
    }

    CompletableFuture<Boolean> answer() {
      return answer.copy();
    }

    boolean current() {
      return revision == permission.revision;
    }

    /// Registers on the EDT for one deferred notification when this revision retires. An already
    /// retired revision also posts a notification. Admission retires the revision even if the
    /// change later fails to save.
    Registration onRetired(Runnable listener) {
      return permission.onRetired(revision, listener);
    }

    /// Commit only session bookkeeping here. Host and module callbacks can reenter the EDT.
    boolean publish(Runnable install) {
      synchronized (permission) {
        if (!current()) return false;
        install.run();
        return true;
      }
    }
  }

  /// One owner per decision file. Admission retires older decisions immediately, even if a prompt
  /// is still open. Disk work never holds the admission monitor while performing IO.
  private static final class Permission {
    private final Path file;
    private final Path lockFile;
    private final Object disk = new Object();
    private final List<Retirement> retirementListeners = new ArrayList<>();
    private volatile long revision;
    private LoadDecision pending;
    private CompletableFuture<Void> lastChange = CompletableFuture.completedFuture(null);

    Permission(Path file) {
      this.file = file;
      this.lockFile = file.resolveSibling(file.getFileName() + ".lock");
    }

    synchronized LoadDecision request(Question question, Executor io) {
      if (pending != null) return pending;
      var decision = new LoadDecision(this, revision);
      pending = decision;
      lastChange
          .handleAsync((unused, failure) -> readForLoad(decision, question.name()), io)
          .thenCompose(saved -> resolve(decision, question, saved, io))
          .whenComplete((allowed, failure) -> finish(decision, allowed, failure));
      return decision;
    }

    private CompletableFuture<Boolean> resolve(
        LoadDecision decision, Question question, Optional<Saved> saved, Executor io) {
      if (!decision.current()) return CompletableFuture.completedFuture(false);
      if (saved.isPresent()) return CompletableFuture.completedFuture(saved.get().allowed());
      var reply =
          CompletableFuture.supplyAsync(
              () -> decision.current() && question.ask(), question.asker());
      decision.lookedUp.complete(null);
      return reply.thenApplyAsync(allowed -> saveReply(decision, question.name(), allowed), io);
    }

    private void finish(LoadDecision decision, Boolean allowed, Throwable failure) {
      synchronized (this) {
        if (pending != decision) return;
        pending = null;
      }
      if (failure == null) decision.answer.complete(allowed);
      else decision.answer.completeExceptionally(failure);
    }

    private Registration onRetired(long observedRevision, Runnable listener) {
      var retirement = new Retirement(listener);
      synchronized (this) {
        // Check and subscribe together so admission cannot pass an unregistered observer.
        if (revision == observedRevision) {
          retirementListeners.add(retirement);
          return retirement;
        }
      }
      retirement.post();
      return retirement;
    }

    CompletableFuture<Void> change(Change change, Executor io) {
      LoadDecision retired;
      List<Retirement> notifications;
      CompletableFuture<Void> written;
      synchronized (this) {
        revision++;
        retired = pending;
        pending = null;
        notifications = List.copyOf(retirementListeners);
        retirementListeners.clear();
        // A failed change is reported to its caller. Later operations still read the saved state.
        written =
            lastChange.handleAsync(
                (unused, failure) ->
                    onDisk(() -> {
                      change.apply(file);
                      return null;
                    }),
                io);
        lastChange = written;
      }
      if (retired != null) retired.answer.complete(false);
      notifications.forEach(Retirement::post);
      return written.copy();
    }

    private final class Retirement implements Registration {
      // Only the EDT touches the listener. Closing releases it even after delivery is queued.
      private Runnable listener;

      private Retirement(Runnable listener) {
        this.listener = listener;
      }

      private void post() {
        SwingUtilities.invokeLater(() -> {
          var delivery = listener;
          listener = null;
          if (delivery != null) delivery.run();
        });
      }

      @Override
      public void close() {
        if (listener == null) return;
        listener = null;
        synchronized (Permission.this) {
          retirementListeners.remove(this);
        }
      }
    }

    private Optional<Saved> readForLoad(LoadDecision decision, String name) {
      if (!decision.current()) return Optional.empty();
      var remembered = read(file);
      if (remembered.isEmpty() || remembered.get().name().equals(name)) return remembered;
      return onDisk(() -> {
        if (!decision.current()) return Optional.empty();
        // Refresh the name without restoring an answer another process just changed or forgot.
        var saved = read(file);
        if (saved.isPresent() && !saved.get().name().equals(name) && decision.current())
          write(file, name, saved.get().allowed());
        return saved;
      });
    }

    private boolean saveReply(LoadDecision decision, String name, boolean allowed) {
      if (!decision.current()) return false;
      return onDisk(() -> {
        if (!decision.current()) return false;
        // The recovery dialog can save from another JVM during a prompt. Honor either refusal.
        var saved = read(file);
        if (saved.isPresent() && !saved.get().allowed()) return false;
        if (!decision.current()) return false;
        if (saved.isEmpty() || !allowed) write(file, name, allowed);
        return allowed;
      });
    }

    private <T> T onDisk(Supplier<T> operation) {
      synchronized (disk) {
        try {
          Files.createDirectories(file.getParent());
          // Forget keeps the lock file so every process locks the same file even across deletion.
          try (var channel =
              FileChannel.open(
                  lockFile,
                  StandardOpenOption.CREATE,
                  StandardOpenOption.WRITE,
                  LinkOption.NOFOLLOW_LINKS)) {
            channel.lock();
            return operation.get();
          }
        } catch (IOException failure) {
          throw new UncheckedIOException("Cannot access extension decision", failure);
        }
      }
    }
  }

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

  private static Optional<Saved> read(Path file) {
    try {
      var attributes =
          Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (!attributes.isRegularFile() || attributes.size() > 4096) {
        throw new IOException("Invalid extension consent file");
      }
      String text = Files.readString(file, StandardCharsets.UTF_8).strip();
      if (text.equals("allowed") || text.equals("declined"))
        return Optional.of(new Saved(UNKNOWN_NAME, text.equals("allowed")));
      Object value = Json.parse(text);
      if (!(value instanceof Map<?, ?> record)
          || !(record.get("name") instanceof String name)
          || name.isBlank()
          || !(record.get("allowed") instanceof Boolean allowed))
        throw new IOException("Invalid extension consent decision");
      return Optional.of(new Saved(name, allowed));
    } catch (NoSuchFileException missing) {
      return Optional.empty();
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
