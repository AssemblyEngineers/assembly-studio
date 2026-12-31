package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Disk events for site inputs and artifacts, excluding engine and Studio scratch outputs. Call
/// [#run()] on a worker thread; callbacks run on that thread.
public final class SiteWatcher implements AutoCloseable {
  private final Path cwd;
  private final @Nullable Path assembly;
  private final Path lock;
  private final Path data;
  private final WatchService service;
  private final Consumer<List<Map<String, Object>>> changes;
  private final Runnable overflow;
  private final Consumer<Exception> failure;
  private final boolean watchWorkspaceFiles;
  private final Map<WatchKey, Path> directories = new HashMap<>();

  public SiteWatcher(
      Path cwd,
      Consumer<List<Map<String, Object>>> changes,
      Runnable overflow,
      Consumer<Exception> failure)
      throws IOException {
    this(cwd, null, changes, overflow, failure, false);
  }

  /// The editor also follows ordinary files. Their events never go to the engine's watcher.
  public static SiteWatcher forWorkspace(
      Path cwd,
      Consumer<List<Map<String, Object>>> changes,
      Runnable overflow,
      Consumer<Exception> failure)
      throws IOException {
    return forWorkspace(cwd, null, changes, overflow, failure);
  }

  public static SiteWatcher forWorkspace(
      Path cwd,
      @Nullable Path assembly,
      Consumer<List<Map<String, Object>>> changes,
      Runnable overflow,
      Consumer<Exception> failure)
      throws IOException {
    return new SiteWatcher(cwd, assembly, changes, overflow, failure, true);
  }

  SiteWatcher(
      Path cwd,
      @Nullable Path assembly,
      Consumer<List<Map<String, Object>>> changes,
      Runnable overflow,
      Consumer<Exception> failure,
      boolean watchWorkspaceFiles)
      throws IOException {
    this.cwd = cwd.toAbsolutePath().normalize();
    this.assembly = assembly;
    this.lock = LibraryStore.lock(assembly != null);
    this.data = assembly == null ? Path.of("data") : assembly.resolve("data");
    this.service = cwd.getFileSystem().newWatchService();
    this.changes = changes;
    this.overflow = overflow;
    this.failure = failure;
    this.watchWorkspaceFiles = watchWorkspaceFiles;
  }

  public void run() {
    try {
      registerTree(cwd, service, directories);
      registerExternalComponents(service, directories);
      changes.accept(List.of());
      while (true) {
        var key = service.take();
        var dir = directories.get(key);
        if (dir == null) continue;
        var batch = collect(dir, key.pollEvents());
        if (!key.reset()) directories.remove(key);
        registerExternalComponents(service, directories);
        publish(batch);
      }
    } catch (ClosedWatchServiceException ignored) {
    } catch (IOException | InterruptedException | RuntimeException e) {
      if (e instanceof InterruptedException) Thread.currentThread().interrupt();
      failure.accept(e);
    }
  }

  private record Batch(
      boolean lostEvents, boolean namespaceChanged, List<Map<String, Object>> files) {}

  private Batch collect(Path directory, List<WatchEvent<?>> events) throws IOException {
    var files = new ArrayList<Map<String, Object>>();
    boolean lostEvents = false;
    boolean namespaceChanged = false;
    for (var event : events) {
      var kind = event.kind();
      if (kind == StandardWatchEventKinds.OVERFLOW) {
        lostEvents = true;
        continue;
      }
      var file = directory.resolve((Path) event.context());
      var relative = file.startsWith(cwd) ? cwd.relativize(file) : null;
      var local = relative == null ? null : local(relative);
      if (local != null && SitePath.caseVariant(local)) {
        namespaceChanged |= namespaceRoot(local);
        continue;
      }
      if (folderEvent(kind, file)) continue;
      if (relevant(file) || watchWorkspaceFiles && workspaceFile(file)) {
        files.add(Map.of("uri", file.toUri().toString(), "type", changeType(kind)));
      }
    }
    return new Batch(lostEvents, namespaceChanged, files);
  }

  private Path local(Path relative) {
    return assembly != null && relative.startsWith(assembly)
        ? assembly.relativize(relative)
        : relative;
  }

  private static boolean namespaceRoot(Path relative) {
    return relative.getNameCount() == (relative.startsWith("data") ? 2 : 1);
  }

  // These are LSP FileChangeType values, independent of the watch service's event kinds.
  private static int changeType(WatchEvent.Kind<?> kind) {
    if (kind == StandardWatchEventKinds.ENTRY_CREATE) return 1;
    if (kind == StandardWatchEventKinds.ENTRY_DELETE) return 3;
    return 2;
  }

  private void publish(Batch batch) {
    // Invalidate before reporting specific files so callers can re-read incomplete state first.
    if (batch.lostEvents()) overflow.run();
    if (batch.namespaceChanged()) changes.accept(List.of());
    if (!batch.files().isEmpty()) changes.accept(List.copyOf(batch.files()));
  }

  /// Follows an event about a folder, and says whether that is all there is to it.
  ///
  /// A folder's own modification only says an entry inside it was added or removed. That entry's
  /// event reports it, or deliberately does not for scratch outputs like .ae/jobs, so the
  /// modification is not reported. It can also be all that is told of a folder that was removed and
  /// made again between two looks at its parent, or made and filled before the first: the folder is
  /// then one nothing watches, and it is watched from here.
  boolean folderEvent(WatchEvent.Kind<?> kind, Path file) throws IOException {
    if (!Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) return false;
    if (kind == StandardWatchEventKinds.ENTRY_MODIFY) {
      if (!directories.containsValue(file)) registerTree(file, service, directories);
      return true;
    }
    if (kind == StandardWatchEventKinds.ENTRY_CREATE) registerTree(file, service, directories);
    return false;
  }

  /// Whether the folder's entries are watched.
  boolean watches(Path directory) {
    return directories.containsValue(directory);
  }

  // Run on a folder the walk has seen and is about to watch, for a test to take it away there.
  Consumer<Path> beforeWatching = directory -> {};

  @Override
  public void close() throws IOException {
    service.close();
  }

  boolean relevant(Path file) {
    if (!file.startsWith(cwd)) return file.toString().endsWith(".jar");
    Path relative = cwd.relativize(file);
    if (SitePath.caseVariant(local(relative))) return false;
    String name = SitePath.slashed(relative);
    if (SitePath.scratch(name) || unwatched(relative)) return false;
    return relative.equals(lock)
        || watchedAnywhere(name)
        || relative.startsWith(data)
        || relative.startsWith(".ae")
        || relative.startsWith(".ae-world")
        || name.equals("receipts")
        || name.startsWith("receipts/")
        || name.equals("index")
        || name.startsWith("index/");
  }

  /// A design file, a kit or a jar, which counts wherever in the site it is.
  private static boolean watchedAnywhere(String name) {
    return name.endsWith(".ae") || name.endsWith(".aekit") || name.endsWith(".jar");
  }

  private boolean workspaceFile(Path file) {
    if (!file.startsWith(cwd)) return false;
    var relative = cwd.relativize(file);
    for (var part : relative) if (part.toString().equalsIgnoreCase(".git")) return false;
    return !unwatched(relative) && !SitePath.scratch(SitePath.slashed(relative));
  }

  /// Whether a path is in a folder at the top of the site that no engine command and no part of
  /// Studio reads: `.git`, and `.claude`, where the agent's runtime keeps files while a turn runs.
  /// Each write there was a site change that refreshed the window, and every folder of a large
  /// `.git` counted towards the most folders the watch takes.
  static boolean unwatched(Path relative) {
    if (relative.getNameCount() == 0) return false;
    var top = relative.getName(0).toString();
    return top.equals(".git") || top.equals(".claude");
  }

  private void registerExternalComponents(WatchService service, Map<WatchKey, Path> directories)
      throws IOException {
    var file = cwd.resolve(lock);
    if (!Files.isRegularFile(file) || Files.size(file) > 8 * 1024 * 1024) return;
    try {
      // A lock without components is refused by the language server, which says so.
      if (!(Json.parse(Files.readString(file)) instanceof Map<?, ?> site)
          || !(site.get("components") instanceof Map<?, ?> components)) return;
      var store = assembly == null ? ".ae" : ".ae-world";
      for (Object value : components.values()) {
        if (!(value instanceof String digest) || !digest.matches("sha256:[0-9a-f]{64}")) continue;
        Path jar = cwd.resolve(store).resolve("components").resolve(digest.substring(7) + ".jar");
        if (!Files.exists(jar)) continue;
        Path target = jar.toRealPath();
        Path parent = target.getParent();
        if (parent != null && !parent.startsWith(cwd) && !directories.containsValue(parent)) {
          if (directories.size() >= 10000) throw new IOException("Too many directories to watch");
          directories.put(
              parent.register(
                  service,
                  StandardWatchEventKinds.ENTRY_CREATE,
                  StandardWatchEventKinds.ENTRY_MODIFY,
                  StandardWatchEventKinds.ENTRY_DELETE),
              parent);
        }
      }
    } catch (IllegalArgumentException | ClassCastException ignored) {
      // An incomplete lock is reported by the language server after the disk change.
    }
  }

  /// Watches `root` and the folders under it, as a folder that appears in the site is.
  void watchTree(Path root) throws IOException {
    registerTree(root, service, directories);
  }

  private void registerTree(Path root, WatchService service, Map<WatchKey, Path> directories)
      throws IOException {
    Files.walkFileTree(
        root,
        new SimpleFileVisitor<>() {
          // A site is written while it is walked. A restore puts a temporary file beside its
          // target and moves it, and removes a folder it emptied, so a name that was listed can be
          // gone when it is read. There is nothing of it to watch. Thrown, it ended the watch, and
          // the engine with it.
          @Override
          public FileVisitResult visitFileFailed(Path file, IOException failure)
              throws IOException {
            if (failure instanceof NoSuchFileException) return FileVisitResult.CONTINUE;
            throw failure;
          }

          @Override
          public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
              throws IOException {
            var relative = cwd.relativize(directory);
            if (SitePath.caseVariant(local(relative))
                || SitePath.scratch(SitePath.slashed(relative))
                || unwatched(relative)) return FileVisitResult.SKIP_SUBTREE;
            beforeWatching.accept(directory);
            // The walk has seen the folder, and it can be gone, or a file by now, before it is
            // looked at again here. As with a name that is gone, there is nothing to watch.
            try {
              if (relative.startsWith(data)) {
                var observed = SitePath.observe(cwd, relative);
                if (observed == null || !observed.attributes().isDirectory())
                  return FileVisitResult.SKIP_SUBTREE;
                observed.verify();
              }
              if (directories.size() >= 10000)
                throw new IOException("Too many directories to watch");
              directories.put(
                  directory.register(
                      service,
                      StandardWatchEventKinds.ENTRY_CREATE,
                      StandardWatchEventKinds.ENTRY_MODIFY,
                      StandardWatchEventKinds.ENTRY_DELETE),
                  directory);
            } catch (NoSuchFileException | NotDirectoryException gone) {
              return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
          }
        });
  }
}
