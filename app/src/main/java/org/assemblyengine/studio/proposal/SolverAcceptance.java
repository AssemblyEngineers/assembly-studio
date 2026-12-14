package org.assemblyengine.studio.proposal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.studio.proposal.SolverOffer.require;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;

/// Store-aware jobs are never previewed by writing into the site. The journal becomes visible with
/// a single rename; its backups outlive the job and are never consumed by rollback.
public final class SolverAcceptance {
  static final Path PENDING = Path.of(".ae/solver-store-accept.pending");
  static final Path LOCK = Path.of(".ae/solver-store-accept.lock");
  private static final int MAX_FILE = 67_108_864, MAX_TOTAL = 268_435_456;
  private final StoreDisk disk;
  private final Path siteAlias;

  public SolverAcceptance(Path site) throws IOException {
    siteAlias = site.toAbsolutePath().normalize();
    try {
      disk = new StoreDisk(siteAlias);
    } catch (IOException failure) {
      throw new Refusal(
          Check.INVALID_SOURCE, new SitePath.ReadFailure(StoreDisk.ROOT, true, failure));
    }
  }

  public record Buffer(String text, Long version) {}

  public interface Host {
    Buffer buffer(Path design) throws IOException;

    String checkpoint() throws IOException;

    void checkpointRolledBack(String checkpoint) throws IOException;

    /// @param accepted every offer the transaction accepted, in solve order
    void checkpointAccepted(List<SolverOffer> accepted) throws IOException;

    boolean current();
  }

  @FunctionalInterface
  interface Progress {
    void durable(String step) throws IOException;
  }

  private interface Locked<T> {
    T run() throws IOException;
  }

  // On POSIX, closing a second descriptor for the same inode can release process-owned locks.
  private static final Set<Path> activeSites = java.util.concurrent.ConcurrentHashMap.newKeySet();

  private <T> T locked(Locked<T> call) throws IOException {
    require(activeSites.add(disk.site), "Another window is accepting a result for this site.");
    try {
      return withFileLock(call);
    } finally {
      activeSites.remove(disk.site);
    }
  }

  private <T> T withFileLock(Locked<T> call) throws IOException {
    try (var ch = lockChannel();
        var lock = ch.tryLock()) {
      require(
          lock != null,
          "Another program is accepting a result for this site. Try again when it finishes.");
      return call.run();
    } catch (OverlappingFileLockException busy) {
      throw new IOException("Another window is accepting a result for this site.", busy);
    }
  }

  private FileChannel lockChannel() throws IOException {
    try {
      var attrs = SitePath.checkReadable(disk.site, LOCK);
      require(
          attrs == null || attrs.isRegularFile(),
          "The solver acceptance lock is not a regular file.");
      return disk.channel(LOCK, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    } catch (SitePath.ReadFailure failure) {
      if (failure.siteRoot()) throw new Refusal(Check.INVALID_SOURCE, failure);
      throw new IOException(failure.getMessage() + " " + failure.permissions() + ".", failure);
    } catch (SolverOffer.Invalid invalid) {
      throw invalid;
    } catch (IOException failure) {
      throw new IOException(
          "Studio cannot open " + LOCK + ". Check the file's permissions.", failure);
    }
  }

  @FunctionalInterface
  interface Restore {
    void run() throws IOException;
  }

  @FunctionalInterface
  public interface Rollback {
    void checkpoint(String checkpoint) throws IOException;
  }

  void withRecoveredLock(Rollback rollback, Restore action) throws IOException {
    locked(() -> {
      recoverLocked(rollback);
      action.run();
      return null;
    });
  }

  void recover(Rollback rollback) throws IOException {
    if (disk.stat(PENDING) != null) withRecoveredLock(rollback, () -> {});
  }

  enum Check {
    PENDING_JOURNAL("Studio could not finish restoring the earlier solve."),
    UNSUPPORTED("Studio cannot save these changes together."),
    RETIRED("This solve is no longer open for review."),
    INVALID_SOURCE("A file or folder is not where the solve expected it."),
    VERSION_MODIFIED("The design file was opened, closed or edited after the solve."),
    DESIGN_MODIFIED("The saved design file changed."),
    BUFFER_MODIFIED("The open design differs from the saved file. Save your changes."),
    DESTINATION_MODIFIED("The earlier result was added, removed or changed."),
    STORE_MODIFIED("The solver's saved files changed or could not be read."),
    GUARD_MISMATCH("The saved files and the solve result came from different designs or solves."),
    STAGED_MODIFIED("A proposed file is missing or changed.");

    private final String reason;

    Check(String reason) {
      this.reason = reason;
    }

    void require(boolean ok) throws Refusal {
      if (!ok) throw new Refusal(this, null);
    }

    void checking(Restore guard) throws IOException {
      checking(() -> {
        guard.run();
        return null;
      });
    }

    <T> T checking(Locked<T> read) throws IOException {
      try {
        return read.run();
      } catch (Refusal failure) {
        throw failure;
      } catch (IOException failure) {
        throw new Refusal(this, failure);
      }
    }

    <T> T reading(Path path, boolean folder, Locked<T> read) throws IOException {
      try {
        return read.run();
      } catch (Refusal failure) {
        throw failure;
      } catch (SitePath.ReadFailure | SolverOffer.Invalid | StoreDisk.FileState failure) {
        throw new Refusal(this, failure);
      } catch (IOException | DirectoryIteratorException failure) {
        throw new Refusal(this, new SitePath.ReadFailure(path, folder, failure));
      }
    }
  }

  static final class Refusal extends IOException {
    final Check check;

    Refusal(Check check, IOException detail) {
      super(message(check, detail), detail);
      this.check = check;
    }

    private static String message(Check check, IOException detail) {
      if (detail instanceof SitePath.ReadFailure failure)
        return failure.getMessage() + " " + failure.permissions() + ", then solve again.";
      String message = detail == null ? check.reason : check.reason + " " + detail.getMessage();
      return message.contains("Solve again") ? message : message + " Solve again.";
    }
  }

  /// Builder-facing text for a known refusal. Technical causes belong in Details.
  public static String refusalMessage(Throwable failure) {
    if (!(failure instanceof Refusal refused)) return null;
    if (refused.check == Check.PENDING_JOURNAL)
      return "Studio couldn’t restore the earlier solve. Keep the pending files, check their permissions, and reopen the site.";
    if (refused.getCause() instanceof SitePath.ReadFailure read)
      return refused.check.reason + " " + read.permissions() + ", then solve again.";
    return refused.check.reason + " Solve again.";
  }

  private SolverOffer prepare(
      SolverOffer.Request request, BooleanSupplier current, Rollback rollback) throws IOException {
    Check.PENDING_JOURNAL.checking(() -> recoverLocked(rollback));
    Check.UNSUPPORTED.checking(request::supported);
    Check.RETIRED.require(current.getAsBoolean());
    return Check.INVALID_SOURCE.checking(() -> {
      var offer = request.bind(siteAlias);
      checkPaths(offer);
      return offer;
    });
  }

  public SolverOffer inspect(
      SolverOffer.Request request, BooleanSupplier current, Rollback rollback) throws IOException {
    return locked(() -> prepare(request, current, rollback));
  }

  /// A correctly named staged file can disappear. Review may show the missing size, but must not
  /// report a staged-file refusal ahead of earlier guards when the builder accepts.
  public record FileSummary(Path path, String change, Long previousSize, Long size) {}

  public List<FileSummary> preview(SolverOffer offer) throws IOException {
    var summaries = new ArrayList<FileSummary>();
    summaries.add(summary(offer.solved(), true));
    for (var file : offer.companions()) summaries.add(summary(file, false));
    return List.copyOf(summaries);
  }

  private FileSummary summary(SolverOffer.Artifact file, boolean solved) throws IOException {
    var source = disk.size(file.from());
    var previous = disk.size(file.to());
    if (source == null) return new FileSummary(file.to(), "Missing", previous, null);
    boolean same =
        previous != null
            && previous.equals(source)
            && disk.copy(file.to(), null, MAX_FILE).digest().equals(file.fingerprint());
    // Accepting a file that is already what the site holds saves nothing, whichever file it is.
    String change =
        previous == null
            ? "New"
            : same ? "Unchanged" : solved ? "Replaces earlier result" : "Changed";
    return new FileSummary(file.to(), change, previous, source);
  }

  public SolverOffer accept(SolverOffer.Request request, Host host) throws IOException {
    return accept(request, host, step -> {});
  }

  SolverOffer accept(SolverOffer.Request request, Host host, Progress progress) throws IOException {
    return acceptAll(List.of(request), host, progress).getFirst();
  }

  /// Accepts every offer of an `ae solve --stale` review set together, or none. Each offer goes
  /// through every check in solve order before any file changes, and the first refusal refuses the
  /// whole set. One transaction and one checkpoint cover every destination, so one undo restores
  /// them all.
  ///
  /// @param requests the offers in solve order
  public List<SolverOffer> acceptSet(List<SolverOffer.Request> requests, Host host)
      throws IOException {
    require(!requests.isEmpty(), "A review set has at least one proposal.");
    return acceptAll(requests, host, step -> {});
  }

  /// One destination and the staged file that is written to it: the last offer in solve order that
  /// moves a store file wins, as the last job of that component left it.
  private record Write(Path to, Path staged) {}

  List<SolverOffer> acceptAll(List<SolverOffer.Request> requests, Host host, Progress progress)
      throws IOException {
    return locked(() -> {
      Check.PENDING_JOURNAL.checking(() -> recoverLocked(host::checkpointRolledBack));
      var work = disk.temporaryDirectory();
      try {
        var offers = new ArrayList<SolverOffer>();
        var entries = new ArrayList<Original>();
        var dirs = new LinkedHashSet<Path>();
        var writes = new LinkedHashMap<Path, Write>();
        var solvedDestinations = new HashSet<Path>();
        // The store each component's earlier offers in the set leave, which a later offer's
        // fingerprint is compared with instead of the destination.
        var stores = new LinkedHashMap<Path, StoreSnapshot>();
        int staged = 0;
        for (var request : requests) {
          Check.UNSUPPORTED.checking(request::supported);
          Check.RETIRED.require(host.current());
          var offer =
              Check.INVALID_SOURCE.checking(() -> {
                var bound = request.bind(siteAlias);
                checkPaths(bound);
                require(
                    solvedDestinations.add(bound.solved().to()),
                    "Two proposals of the set replace " + bound.solved().to() + ".");
                return bound;
              });
          checkDesign(offer, host);
          var solved = offer.solved();
          Check.DESTINATION_MODIFIED.reading(
              solved.to(),
              false,
              () -> {
                backup(work, entries, dirs, solved.to());
                Check.DESTINATION_MODIFIED.require(
                    Objects.equals(entries.getLast().hash(), offer.previousFingerprint()));
                return null;
              });
          var store = offer.store() == null ? null : storeBefore(offer, stores);
          var solvedCopy = work.resolve("copy-" + staged++);
          verified(solved, solvedCopy, Long.MAX_VALUE);
          writes.put(solved.to(), new Write(solved.to(), solvedCopy));
          for (var file : offer.companions()) {
            var copy = work.resolve("copy-" + staged++);
            var size = verified(file, copy, MAX_FILE);
            var name = offer.store().relativize(file.to()).toString();
            store.sizes().put(name, size);
            store.hashes().put(name, file.fingerprint());
            int slash = name.indexOf('/');
            if (slash > 0) store.hashes().put(name.substring(0, slash + 1), null);
            if (!writes.containsKey(file.to()))
              Check.STORE_MODIFIED.reading(
                  file.to(),
                  false,
                  () -> {
                    backup(work, entries, dirs, file.to());
                    return null;
                  });
            writes.put(file.to(), new Write(file.to(), copy));
          }
          if (store != null) Check.STAGED_MODIFIED.checking(() -> limits(store.sizes()));
          offers.add(offer);
        }
        var checkpoint = host.checkpoint();
        var storeRoots =
            offers.stream().map(SolverOffer::store).filter(Objects::nonNull).distinct();
        var journal =
            new Journal(
                checkpoint, storeRoots.toList(), entries, List.copyOf(dirs), offers.size() > 1);
        var manifest = journal.bytes();
        // Each destination's new bytes sit beside its backup under the same index.
        int index = 0;
        for (var original : entries) {
          disk.move(writes.get(original.path()).staged(), work.resolve("new-" + index++));
        }
        // A store file a later offer of the set replaced left its copy behind, and recovery
        // refuses any entry the journal does not name.
        for (int i = 0; i < staged; i++) disk.delete(work.resolve("copy-" + i), false);
        disk.write(work.resolve("manifest"), manifest);
        disk.sync(work);
        Check.RETIRED.require(host.current());
        for (var offer : offers) checkDesign(offer, host);
        try {
          disk.move(work, PENDING);
          progress.durable("staged");
          for (var dir : dirs) disk.mkdir(dir);
          int i = 0;
          for (var original : entries) {
            disk.move(PENDING.resolve("new-" + i++), original.path());
            progress.durable(original.path().toString());
          }
          progress.durable("synced");
          host.checkpointAccepted(List.copyOf(offers));
          progress.durable("checkpointed");
          disk.write(PENDING.resolve("commit.tmp"), StoreDisk.hash(manifest).getBytes(UTF_8));
          disk.move(PENDING.resolve("commit.tmp"), PENDING.resolve("committed"));
        } catch (IOException | RuntimeException failure) {
          // A marker whose directory sync failed is not a committed acceptance.
          try {
            Check.PENDING_JOURNAL.checking(() -> {
              disk.delete(PENDING.resolve("committed"), false);
              recoverLocked(host::checkpointRolledBack);
            });
          } catch (Refusal restoring) {
            restoring.addSuppressed(failure);
            throw restoring;
          }
          throw failure;
        }
        progress.durable("committed");
        // Cleanup cannot reverse a durable commit.
        try {
          retire();
        } catch (IOException cleanup) {
          System.getLogger(SolverAcceptance.class.getName())
              .log(
                  System.Logger.Level.WARNING,
                  "The result is committed; its journal could not be retired.",
                  cleanup);
        }
        return List.copyOf(offers);
      } finally {
        disk.removeWork(work);
      }
    });
  }

  /// Checks an offer's store fingerprint and guards, against the destination store for the first
  /// offer of its component and against what the set's earlier offers leave for a later one.
  ///
  /// @return the store as this offer leaves it, which the caller updates with its files
  private StoreSnapshot storeBefore(SolverOffer offer, Map<Path, StoreSnapshot> stores)
      throws IOException {
    var store = stores.get(offer.store());
    if (store == null) {
      store = Check.STORE_MODIFIED.reading(offer.store(), true, () -> capture(offer.store()));
      stores.put(offer.store(), store);
    }
    Check.STORE_MODIFIED.require(store.fingerprint().equals(offer.capture()));
    Check.GUARD_MISMATCH.require(
        offer.designFingerprint().equals(offer.storeDesignFingerprint())
            && offer.solved().fingerprint().equals(offer.storeSolutionFingerprint()));
    return store;
  }

  private void checkPaths(SolverOffer offer) throws IOException {
    SitePath.requireWritable(disk.site, offer.solved().to());
    plain(offer.design());
    if (offer.store() != null) {
      SitePath.requireWritable(disk.site, offer.store());
      var root = SitePath.checkReadable(disk.site, offer.store());
      require(root == null || root.isDirectory(), "Expected a folder at " + offer.store());
    }
    plain(offer.solved().from());
    plain(offer.solved().to());
    for (var file : offer.companions()) {
      plain(file.from());
      plain(file.to());
    }
  }

  private void plain(Path path) throws IOException {
    var attributes = SitePath.checkReadable(disk.site, path);
    require(
        attributes == null || attributes.isRegularFile(),
        "Expected a regular file at " + path + ". Solve again.");
  }

  private void checkDesign(SolverOffer offer, Host host) throws IOException {
    var b = Check.BUFFER_MODIFIED.reading(offer.design(), false, () -> host.buffer(offer.design()));
    Check.VERSION_MODIFIED.require(
        b == null
            ? offer.version() == null
            : b.version() != null && b.version().equals(offer.version()));
    Check.DESIGN_MODIFIED.require(
        Check.DESIGN_MODIFIED
            .reading(offer.design(), false, () -> disk.copy(offer.design(), null, Long.MAX_VALUE))
            .digest()
            .equals(offer.designFingerprint()));
    Check.BUFFER_MODIFIED.require(
        b == null || StoreDisk.hash(b.text().getBytes(UTF_8)).equals(offer.designFingerprint()));
  }

  private long verified(SolverOffer.Artifact artifact, Path staged, long limit) throws IOException {
    var copy =
        Check.STAGED_MODIFIED.reading(
            artifact.from(), false, () -> disk.copy(artifact.from(), staged, limit));
    Check.STAGED_MODIFIED.require(copy.digest().equals(artifact.fingerprint()));
    return copy.size();
  }

  static void limits(Map<String, Long> sizes) throws IOException {
    require(
        sizes.size() <= 1024
            && sizes.values().stream().mapToLong(Long::longValue).sum() <= MAX_TOTAL,
        "The solver's saved files exceed the store limit.");
  }

  /// Directory markers participate in the fingerprint, but not in the file count or byte budget.
  record StoreSnapshot(SortedMap<String, String> hashes, Map<String, Long> sizes) {
    String fingerprint() {
      var rows =
          hashes.entrySet().stream().map(e -> Arrays.asList(e.getKey(), e.getValue())).toList();
      return StoreDisk.hash(Json.encode(rows).getBytes(UTF_8));
    }
  }

  StoreSnapshot capture(Path root) throws IOException {
    var snapshot = new StoreSnapshot(new TreeMap<>(), new HashMap<>());
    if (root != null && disk.stat(root) != null) captureEntries(root, "", snapshot, 0);
    return snapshot;
  }

  private long captureEntries(Path directory, String prefix, StoreSnapshot snapshot, long total)
      throws IOException {
    return Check.STORE_MODIFIED.reading(
        directory, true, () -> captureDirectory(directory, prefix, snapshot, total));
  }

  private long captureDirectory(Path directory, String prefix, StoreSnapshot snapshot, long total)
      throws IOException {
    var observed = SitePath.observe(disk.site, directory);
    require(
        observed != null && observed.attributes().isDirectory(),
        "The saved folder changed: " + directory);
    try (var entries = disk.directory(directory)) {
      for (var child : entries) {
        String name = child.getFileName().toString();
        var path = directory.resolve(name);
        var attributes = disk.stat(path);
        require(attributes != null, "A saved file disappeared. Solve again: " + path);
        if (attributes.isDirectory()) {
          require(
              prefix.isEmpty() && SolverOffer.ELEMENT.matcher(name).matches(),
              "Invalid folder in the solver's saved files: " + path);
          snapshot.hashes().put(name + "/", null);
          total = captureEntries(path, name + "/", snapshot, total);
        } else {
          require(
              attributes.isRegularFile()
                  && SolverOffer.validName(name)
                  && snapshot.sizes().size() < 1024,
              "The solver's saved files have invalid names or exceed the store limit: " + path);
          long remaining = Math.min(MAX_FILE, MAX_TOTAL - total);
          var copy =
              Check.STORE_MODIFIED.reading(path, false, () -> disk.copy(path, null, remaining));
          total += copy.size();
          snapshot.sizes().put(prefix + name, copy.size());
          snapshot.hashes().put(prefix + name, copy.digest());
        }
      }
    }
    observed.verify();
    return total;
  }

  private record Original(Path path, String hash) {}

  private void backup(Path work, List<Original> entries, Set<Path> dirs, Path target)
      throws IOException {
    var missing = new ArrayDeque<Path>();
    for (Path p = target.getParent(); p != null && disk.stat(p) == null; p = p.getParent())
      missing.push(p);
    dirs.addAll(missing);
    var old =
        disk.stat(target) == null
            ? null
            : disk.copy(target, work.resolve("old-" + entries.size()), Long.MAX_VALUE).digest();
    entries.add(new Original(target, old));
  }

  /// Version 2 records one solve and its store. Version 3 records a review set: several solved
  /// files, each followed by its store files, and every store the set writes.
  private record Journal(
      String checkpoint, List<Path> stores, List<Original> entries, List<Path> dirs, boolean set) {
    byte[] bytes() {
      var json = new LinkedHashMap<String, Object>();
      json.put("version", set ? 3L : 2L);
      json.put("checkpoint", checkpoint);
      if (set) json.put("stores", stores.stream().map(Path::toString).toList());
      else json.put("store", stores.isEmpty() ? "" : stores.getFirst().toString());
      json.put(
          "files",
          entries.stream()
              .map(e -> List.of(e.path().toString(), e.hash() == null ? "absent" : e.hash()))
              .toList());
      json.put("directories", dirs.stream().map(Path::toString).toList());
      return Json.encode(json).getBytes(UTF_8);
    }

    static Journal parse(byte[] bytes) throws IOException {
      try {
        var obj = Json.object(Json.parse(new String(bytes, UTF_8)));
        boolean set = Long.valueOf(3).equals(obj.get("version"));
        require(
            set
                ? obj.keySet()
                    .equals(Set.of("version", "checkpoint", "stores", "files", "directories"))
                : obj.keySet()
                        .equals(Set.of("version", "checkpoint", "store", "files", "directories"))
                    && Long.valueOf(2).equals(obj.get("version")),
            "Unsupported journal format.");
        String checkpoint = (String) obj.get("checkpoint");
        require(SolverOffer.HASH.matcher(checkpoint).matches(), "Invalid checkpoint identifier.");
        var roots = new ArrayList<String>();
        if (set) Json.array(obj.get("stores")).forEach(root -> roots.add((String) root));
        else if (!((String) obj.get("store")).isEmpty()) roots.add((String) obj.get("store"));
        var stores = new ArrayList<Path>();
        for (var root : roots) {
          require(SolverOffer.ROOT.matcher(root).matches(), "Invalid journal store.");
          require(!stores.contains(Path.of(root)), "Invalid journal store.");
          stores.add(Path.of(root));
        }
        var rows = Json.array(obj.get("files"));
        require(
            !rows.isEmpty() && rows.size() <= (set ? 1025 * 1024 : 1025),
            "Invalid journal file count.");
        var entries = new ArrayList<Original>();
        var paths = new HashSet<Path>();
        var owners = new HashSet<String>();
        for (var row : rows) {
          var pair = Json.array(row);
          require(pair.size() == 2, "Invalid journal entry.");
          String name = (String) pair.get(0);
          var p = Path.of(name);
          var hash = (String) pair.get(1);
          require(
              p.toString().equals(name)
                  && paths.add(p)
                  && ("absent".equals(hash) || SolverOffer.HASH.matcher(hash).matches()),
              "Invalid journal backup.");
          var data = SolverOffer.DATA.matcher(name);
          boolean solved = data.matches() && (entries.isEmpty() || set);
          require(!entries.isEmpty() || solved, "Invalid journal destination.");
          if (solved) owners.add(data.group(1));
          entries.add(new Original(p, "absent".equals(hash) ? null : hash));
        }
        for (var entry : entries) {
          var p = entry.path();
          if (SolverOffer.DATA.matcher(p.toString()).matches()
              && (set || entry == entries.getFirst())) continue;
          boolean valid = false;
          for (var store : stores)
            if (p.startsWith(store))
              for (var owner : owners)
                valid |= SolverOffer.writablePath(store.relativize(p).toString(), owner);
          require(valid, "Invalid journal destination.");
        }
        var dirs = new LinkedHashSet<Path>();
        for (var name : Json.array(obj.get("directories"))) {
          var dir = Path.of((String) name);
          boolean known = dir.equals(Path.of("data")) || dir.equals(Path.of("data/solved"));
          for (var store : stores) {
            known |= dir.equals(store) || dir.equals(store.getParent());
            for (var owner : owners) known |= dir.equals(store.resolve(owner));
          }
          require(
              known && dirs.add(dir) && paths.stream().anyMatch(p -> p.startsWith(dir)),
              "Invalid journal directory.");
        }
        return new Journal(checkpoint, List.copyOf(stores), entries, List.copyOf(dirs), set);
      } catch (RuntimeException invalid) {
        throw new IOException("Invalid solver acceptance journal.", invalid);
      }
    }
  }

  private void recoverLocked(Rollback rollback) throws IOException {
    try {
      if (disk.stat(PENDING) == null) return;
      var bytes = disk.read(PENDING.resolve("manifest"), 1 << 20);
      var j = Journal.parse(bytes);
      var allowed = new HashSet<>(Set.of("manifest", "committed", "commit.tmp", "restore"));
      for (int i = 0; i < j.entries().size(); i++) {
        allowed.add("new-" + i);
        if (j.entries().get(i).hash() != null) allowed.add("old-" + i);
      }
      try (var directory = disk.directory(PENDING)) {
        for (var child : directory) {
          var name = child.getFileName();
          require(
              allowed.contains(name.toString()) && disk.stat(PENDING.resolve(name)).isRegularFile(),
              "The journal contains an unsupported entry.");
        }
      }
      if (disk.stat(PENDING.resolve("committed")) != null) {
        require(
            new String(disk.read(PENDING.resolve("committed"), 128), UTF_8)
                .equals(StoreDisk.hash(bytes)),
            "Invalid commit marker.");
      } else {
        // Validate every retained backup before rolling back even one destination.
        for (int i = 0; i < j.entries().size(); i++) {
          var hash = j.entries().get(i).hash();
          if (hash != null)
            require(
                disk.copy(PENDING.resolve("old-" + i), null, Long.MAX_VALUE).digest().equals(hash),
                "A solver acceptance backup is missing or changed.");
        }
        for (int i = j.entries().size() - 1; i >= 0; i--) {
          var e = j.entries().get(i);
          if (e.hash() == null) disk.delete(e.path(), false);
          else {
            var temp = PENDING.resolve("restore");
            disk.delete(temp, false);
            disk.copy(PENDING.resolve("old-" + i), temp, Long.MAX_VALUE);
            disk.move(temp, e.path());
          }
        }
        for (var dir : j.dirs().reversed()) disk.delete(dir, true);
        rollback.checkpoint(j.checkpoint());
      }
      retire();
    } catch (IOException | RuntimeException invalid) {
      throw new IOException(
          "Studio could not restore the earlier solve. "
              + "Keep the pending files and check their permissions.",
          invalid);
    }
  }

  private void retire() throws IOException {
    var done = disk.temporaryDirectory();
    disk.move(PENDING, done);
    disk.removeWork(done);
  }
}
