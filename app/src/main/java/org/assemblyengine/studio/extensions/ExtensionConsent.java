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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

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

  /// A request that finds one already pending joins it and shares its answer. Every request offers
  /// to ask the question, through its own `asker`, which runs the offer later on the EDT. The first
  /// offer to run asks. `asker` also identifies the requester to [LoadDecision#withdraw].
  LoadDecision request(
      String name, String fingerprint, BiPredicate<String, String> prompt, Executor asker) {
    return request(name, fingerprint, LoadPrompt.onReturn(prompt), asker);
  }

  LoadDecision request(String name, String fingerprint, LoadPrompt prompt, Executor asker) {
    return permission(fingerprint).request(new Offer(name, fingerprint, prompt, asker), io);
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

  /// One window's readiness to ask.
  private record Offer(String name, String fingerprint, LoadPrompt prompt, Executor asker) {
    LoadChoice ask(Consumer<LoadChoice> reply) {
      return prompt.ask(name, fingerprint, reply);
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
    private final SharedQuestion question = new SharedQuestion(this::current);
    private volatile boolean leftOpen;

    private LoadDecision(Permission permission, long revision) {
      this.permission = permission;
      this.revision = revision;
      answer.whenComplete((allowed, failure) -> lookedUp.complete(null));
    }

    /// Completes once the saved answer has been looked up and any question it leaves open is with
    /// the askers of those who joined, without waiting for the reply. A later request hands its
    /// offer to its asker before it returns.
    CompletableFuture<Void> lookedUp() {
      return lookedUp.copy();
    }

    CompletableFuture<Boolean> answer() {
      return answer.copy();
    }

    /// Whether the answer is no only because the question was closed without a choice, so that
    /// nothing was saved.
    boolean leftOpen() {
      return leftOpen;
    }

    boolean current() {
      return revision == permission.revision;
    }

    /// Takes back the offer made through `asker`, whose window can no longer ask. A reply still due
    /// from that window is not used. Once no offer is left the request is cancelled, so that a
    /// later one asks again. A reply already given stands.
    void withdraw(Executor asker) {
      permission.withdraw(this, asker);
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

  /// The one question about a decision, which every request that joined offers to ask. One offer
  /// asks at a time and the rest stand by, so that another window asks if that one goes away. The
  /// first reply settles it, even while the prompt that gave it has yet to return. This monitor
  /// guards `offers` and every field that is not final, and is released before an asker or a prompt
  /// runs.
  private static final class SharedQuestion {
    private final BooleanSupplier current;
    private final List<Offer> offers = new ArrayList<>();
    private final CompletableFuture<LoadChoice> reply = new CompletableFuture<>();

    /// No saved answer was found, so offers go to their askers.
    private boolean open;

    /// The offer whose reply is awaited.
    private @Nullable Offer asking;

    /// A prompt has replied or failed, which settles the question for everyone.
    private boolean replied;

    private SharedQuestion(BooleanSupplier current) {
      this.current = current;
    }

    /// Returns true when the caller has to hand the offer to its asker. Until the question opens,
    /// [#open] does that.
    synchronized boolean join(Offer offer) {
      if (replied) return false;
      offers.add(offer);
      return open;
    }

    CompletableFuture<LoadChoice> open() {
      List<Offer> waiting;
      synchronized (this) {
        open = true;
        waiting = List.copyOf(offers);
      }
      waiting.forEach(this::handOver);
      return reply;
    }

    void handOver(Offer offer) {
      offer.asker().execute(() -> ask(offer));
    }

    /// Returns the offers to hand over again, which there are when the withdrawn one was asking, or
    /// nothing once no offer is left.
    synchronized Optional<List<Offer>> withdraw(Executor asker) {
      if (!offers.removeIf(offer -> offer.asker() == asker)) return Optional.of(List.of());
      boolean wasAsking = asking != null && asking.asker() == asker;
      if (wasAsking) asking = null;
      if (offers.isEmpty()) return Optional.empty();
      return Optional.of(wasAsking ? List.copyOf(offers) : List.of());
    }

    // Returns at once when there is nothing to ask, so the asker's later questions are not held up.
    private void ask(Offer offer) {
      synchronized (this) {
        if (!current.getAsBoolean() || asking != null || !offers.contains(offer)) return;
        asking = offer;
      }
      LoadChoice returned;
      try {
        returned = offer.ask(choice -> answer(offer, choice));
      } catch (Throwable failure) {
        if (settle(offer)) reply.completeExceptionally(failure);
        else
          LoggerFactory.getLogger(ExtensionConsent.class)
              .warn("A settled extension question failed", TraceOnly.of(failure));
        return;
      }
      answer(offer, returned);
    }

    // This can run inside a click. The only thing waiting on `reply` is the save, which goes to the
    // consent executor, so no module code runs here: each window hears once the save is done and
    // loads in an EDT event of its own.
    private void answer(Offer offer, LoadChoice choice) {
      if (settle(offer)) reply.complete(choice);
    }

    // False once the offer has replied, and when it was withdrawn before it did.
    private synchronized boolean settle(Offer offer) {
      if (asking != offer) return false;
      asking = null;
      replied = true;
      offers.clear();
      return true;
    }
  }

  /// One owner per decision file. Admission retires older decisions immediately, even if a prompt
  /// is still open. Disk work never holds the admission monitor while performing IO. That monitor
  /// guards `pending`, `lastChange`, `retirementListeners` and writes of `revision`.
  private static final class Permission {
    private final Path file;
    private final Path lockFile;
    private final Object disk = new Object();
    private final List<Retirement> retirementListeners = new ArrayList<>();
    private volatile long revision;
    private @Nullable LoadDecision pending;
    private CompletableFuture<Void> lastChange = CompletableFuture.completedFuture(null);

    Permission(Path file) {
      this.file = file;
      this.lockFile = file.resolveSibling(file.getFileName() + ".lock");
    }

    LoadDecision request(Offer offer, Executor io) {
      LoadDecision decision;
      CompletableFuture<Void> previous = null;
      boolean handOver;
      synchronized (this) {
        if (pending == null) {
          pending = new LoadDecision(this, revision);
          previous = lastChange;
        }
        decision = pending;
        handOver = decision.question.join(offer);
      }
      if (handOver) decision.question.handOver(offer);
      if (previous != null) begin(decision, offer.name(), previous, io);
      return decision;
    }

    private void begin(
        LoadDecision decision, String name, CompletableFuture<Void> previous, Executor io) {
      previous
          .handleAsync((unused, failure) -> readForLoad(decision, name), io)
          .thenCompose(saved -> resolve(decision, name, saved, io))
          .whenComplete((allowed, failure) -> finish(decision, allowed, failure));
    }

    private CompletableFuture<Boolean> resolve(
        LoadDecision decision, String name, Optional<Saved> saved, Executor io) {
      if (!decision.current()) return CompletableFuture.completedFuture(false);
      if (saved.isPresent()) return CompletableFuture.completedFuture(saved.get().allowed());
      var reply = decision.question.open();
      decision.lookedUp.complete(null);
      return reply.thenApplyAsync(choice -> settleChoice(decision, name, choice), io);
    }

    private boolean settleChoice(LoadDecision decision, String name, LoadChoice choice) {
      if (choice == LoadChoice.NONE) {
        decision.leftOpen = true;
        return false;
      }
      return saveReply(decision, name, choice == LoadChoice.LOAD);
    }

    private void withdraw(LoadDecision decision, Executor asker) {
      Optional<List<Offer>> again;
      synchronized (this) {
        again = decision.question.withdraw(asker);
        // Cleared together with the last offer, so that no request joins a question nobody asks.
        if (again.isEmpty() && pending == decision) pending = null;
      }
      if (again.isPresent()) again.get().forEach(decision.question::handOver);
      else
        decision.answer.completeExceptionally(
            new CancellationException("The site stopped loading extensions"));
    }

    private void finish(
        LoadDecision decision, @Nullable Boolean allowed, @Nullable Throwable failure) {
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
      private @Nullable Runnable listener;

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
