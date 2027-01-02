package org.assemblyengine.studio.contracts;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// The folder of a world or site, opened once and held while an action reads and changes it.
///
/// Below it every folder is reached from the one held open, one name at a time and following no
/// link. Checking a real path and then reopening it by name would allow a changed ancestor to
/// redirect a copy or a restore. A folder that is moved while a file in it is being written takes
/// the write with it, which is why [#requireInPlace] looks again before an action throws away what
/// it would need to do its work over.
///
/// [WorldFiles] routes the paths below a held folder here, so code that is given a path does not
/// reopen the world by name.
public final class WorldFolder implements AutoCloseable {
  private static final Path ROOT = Path.of("");
  private static final Path HERE = Path.of(".");

  /// What a refusal tells the person to do when it was found while opening a world.
  public static final String REOPEN = "Put the folder back and reopen the site.";

  private static final ScopedValue<WorldFolder> HELD = ScopedValue.newInstance();

  /// Bound only by tests, which change folders between one operation and the next.
  public static final ScopedValue<Consumer<String>> STEPS = ScopedValue.newInstance();

  /// What the person can do when a folder is found to be a link or moved. The action that knows
  /// what it leaves behind binds its own sentence.
  private static final ScopedValue<String> ADVICE = ScopedValue.newInstance();

  /// A folder that is a link now, or is not where the action left files in it.
  public static final class Swapped extends IOException {
    private Swapped(Path folder) {
      super(
          (folder.equals(ROOT) ? "The site folder" : SitePath.slashed(folder))
              + " is a link or was moved. "
              + ADVICE.orElse("Put the folder back and try again."));
    }
  }

  /// A place below a held folder.
  record Place(WorldFolder folder, Path relative) {}

  @FunctionalInterface
  interface ViewRead<V, A> {
    A read(V view) throws IOException;
  }

  /// A folder kept open to be looked into again, with what it was when it was walked to.
  private record Kept(SecureDirectoryStream<Path> directory, @Nullable Object key) {}

  private static final int MOST_KEPT = 16;

  private final Path root;
  private final Path real;
  private final SecureDirectoryStream<Path> held;

  /// The folders the action put files in, with what each was then.
  private final Map<Path, Object> filled = new LinkedHashMap<>();

  /// The folders looked into last, the one used longest ago first. An accept in a world of some
  /// thousand files asks about its entries some hundred thousand times, and walking to each of
  /// those takes several times longer than everything else it does.
  private final Map<Path, Kept> kept = new LinkedHashMap<>(MOST_KEPT, 0.75f, true);

  private WorldFolder(Path root, Path real, SecureDirectoryStream<Path> held) {
    this.root = root;
    this.real = real;
    this.held = held;
  }

  /// Opens `root` to be held, or returns null where a folder cannot be held.
  ///
  /// Null is what Windows gets: Java has no [SecureDirectoryStream] there, so the folders of a
  /// world cannot be reached from one that is open, and restoring still goes by path. ASS-933 is to
  /// hold them there. It needs the same operations this class has, relative to open handles.
  public static @Nullable WorldFolder open(Path root) throws IOException {
    // A world that is a link is refused by the checks that come next, as a path.
    if (Files.isSymbolicLink(root)) return null;
    var stream = Files.newDirectoryStream(root);
    if (stream instanceof SecureDirectoryStream<Path> secure) {
      try {
        return new WorldFolder(root, root.toRealPath(), secure);
      } catch (IOException failure) {
        stream.close();
        throw failure;
      }
    }
    stream.close();
    return null;
  }

  /// Whether the folder at `root` is the one this thread holds.
  public static boolean holding(Path root) {
    return HELD.isBound() && ROOT.equals(HELD.get().relative(root));
  }

  /// Runs `action` with this folder held, on this thread.
  public <T extends @Nullable Object, X extends Throwable> T during(
      ScopedValue.CallableOp<T, X> action) throws X {
    return ScopedValue.where(HELD, this).call(action);
  }

  /// Runs `action` with `advice` as what a refusal tells the person to do next.
  public static <T extends @Nullable Object, X extends Throwable> T advising(
      String advice, ScopedValue.CallableOp<T, X> action) throws X {
    return ScopedValue.where(ADVICE, advice).call(action);
  }

  @Override
  public void close() throws IOException {
    try (held) {
      for (var folder : kept.values()) folder.directory().close();
      kept.clear();
    }
  }

  /// Refuses when a folder the action changed is no longer the folder at its name, from the path of
  /// the world down. Call it before a journal or a record of the earlier files is retired. It looks
  /// at folders only, so a file that is edited once the action is done does not fail it.
  public static void requireInPlace() throws IOException {
    if (!HELD.isBound()) return;
    var folder = HELD.get();
    if (folder.filled.isEmpty()) return;
    // Files in a world that was moved away are not in the one people will open.
    if (!folder.rootInPlace()) throw new Swapped(ROOT);
    for (var entry : folder.filled.entrySet()) {
      Object now;
      try (var opened = folder.descend(entry.getKey())) {
        now = fileKey(opened);
      } catch (NoSuchFileException | NotDirectoryException moved) {
        throw new Swapped(entry.getKey());
      }
      if (!entry.getValue().equals(now)) throw new Swapped(entry.getKey());
    }
  }

  private boolean rootInPlace() throws IOException {
    try {
      var now = Files.readAttributes(root, BasicFileAttributes.class, NOFOLLOW_LINKS).fileKey();
      return Objects.equals(fileKey(held), now);
    } catch (NoSuchFileException | NotDirectoryException moved) {
      return false;
    }
  }

  /// Opens the folder at `relative` below `root`, following no link on the way down.
  public static SecureDirectoryStream<Path> directory(Path root, @Nullable Path relative)
      throws IOException {
    var holder = heldAt(root);
    if (holder != null) return holder.descend(relative);
    DirectoryStream<Path> stream;
    try {
      stream = Files.newDirectoryStream(root);
    } catch (IOException failure) {
      throw new SitePath.ReadFailure(ROOT, true, failure);
    }
    if (!(stream instanceof SecureDirectoryStream<Path> dir)) {
      stream.close();
      throw new IOException("This filesystem cannot open the solver files safely.");
    }
    return walk(dir, relative);
  }

  /// Opens a file below `root`. The options must include [java.nio.file.LinkOption#NOFOLLOW_LINKS].
  public static FileChannel channel(Path root, Path relative, Set<? extends OpenOption> options)
      throws IOException {
    var holder = heldAt(root);
    if (holder != null) return syncable(holder.open(relative, options));
    try (var directory = directory(root, relative.getParent())) {
      step(options.contains(WRITE) ? "write" : "open", relative);
      return syncable(directory.newByteChannel(relative.getFileName(), options));
    }
  }

  private static FileChannel syncable(SeekableByteChannel opened) throws IOException {
    if (opened instanceof FileChannel file) return file;
    opened.close();
    throw new IOException("The filesystem cannot sync solver files.");
  }

  /// Forces the names in a folder to disk.
  public static void sync(Path root, @Nullable Path relative) throws IOException {
    try (var directory = directory(root, relative);
        var channel = directory.newByteChannel(HERE, Set.of(READ, NOFOLLOW_LINKS))) {
      if (!(channel instanceof FileChannel file))
        throw new IOException("Cannot sync the site directory.");
      DurableFiles.forceOpen(file);
    }
  }

  /// Renames within `root`, replacing a file at `target`.
  public static void rename(Path root, Path source, Path target) throws IOException {
    try (var from = directory(root, source.getParent());
        var to = directory(root, target.getParent())) {
      step("rename", target);
      boolean folder = view(from, source.getFileName()).readAttributes().isDirectory();
      from.move(source.getFileName(), to, target.getFileName());
      var holder = heldAt(root);
      if (holder == null) return;
      if (folder) holder.forget(source);
      holder.remember(to, target.getParent());
    }
  }

  /// Removes a file, or an empty folder when `folder` is set.
  public static void delete(Path root, Path relative, boolean folder) throws IOException {
    try (var directory = directory(root, relative.getParent())) {
      step("delete", relative);
      if (folder) directory.deleteDirectory(relative.getFileName());
      else directory.deleteFile(relative.getFileName());
      var holder = heldAt(root);
      if (holder == null) return;
      if (folder) holder.forget(relative);
      holder.remember(directory, relative.getParent());
    }
  }

  /// Creates a folder below `root`, whose parent is there already.
  ///
  /// Java cannot create a folder in one that is held open. The folder is made in a private one
  /// directly under the root, where it gets the mode any new folder gets, and is renamed into the
  /// held destination. Should the root's name point elsewhere meanwhile, the made folder is not
  /// found through the held root and nothing is installed.
  public static void createFolder(Path root, Path relative, String prefix) throws IOException {
    try (var to = directory(root, relative.getParent())) {
      // A rename would take the place of an empty folder already there.
      if (exists(to, relative.getFileName()))
        throw new FileAlreadyExistsException(root.resolve(relative).toString());
    }
    var temporary = createTemporaryFolder(root, prefix);
    var made = temporary.resolve("folder");
    try {
      step("mkdir", made);
      Files.createDirectory(root.resolve(made));
      rename(root, made, relative);
      requireFolder(root, relative);
      sync(root, relative.getParent());
    } finally {
      deleteIfThere(root, made);
      deleteIfThere(root, temporary);
    }
  }

  /// What was made by name may have been replaced by a link before it was moved into place. The
  /// link is taken out again.
  private static void requireFolder(Path root, Path relative) throws IOException {
    BasicFileAttributes installed;
    try (var directory = directory(root, relative.getParent())) {
      installed = view(directory, relative.getFileName()).readAttributes();
    }
    if (installed.isDirectory()) return;
    if (installed.isSymbolicLink()) delete(root, relative, false);
    throw new Swapped(relative);
  }

  /// A new private folder directly under `root`, as its name there.
  public static Path createTemporaryFolder(Path root, String prefix) throws IOException {
    step("mkdir", Path.of(prefix));
    var created = Files.createTempDirectory(root, prefix).getFileName();
    try (var directory = directory(root, null)) {
      // A folder made by name elsewhere is left there, empty, and is not used.
      if (!exists(directory, created)) throw new Swapped(ROOT);
    }
    return created;
  }

  /// The held folder and the names below it, when `path` is in the folder this thread holds.
  static @Nullable Place place(Path path) {
    if (!HELD.isBound()) return null;
    var holder = HELD.get();
    var relative = holder.relative(path);
    return relative == null ? null : new Place(holder, relative);
  }

  /// The root the held folder was opened by.
  Path root() {
    return root;
  }

  /// The real path of the held folder as it was opened.
  Path real() {
    return real;
  }

  /// Reads the entry at `relative`, a link itself when it is one.
  <V extends FileAttributeView, A> A read(Path relative, Class<V> type, ViewRead<V, A> read)
      throws IOException {
    if (relative.equals(ROOT)) {
      step("look", relative);
      return read.read(Objects.requireNonNull(held.getFileAttributeView(type)));
    }
    var parent = lookInto(relative.getParent());
    step("look", relative);
    return read.read(
        Objects.requireNonNull(
            parent.getFileAttributeView(relative.getFileName(), type, NOFOLLOW_LINKS)));
  }

  /// The folder at `relative`, to reach one entry of it. It is this object's to close.
  ///
  /// A folder walked to before is used again only while its name still leads to it, which one
  /// question by name tells. Otherwise it is walked to anew, so that a swapped folder is refused as
  /// it is everywhere else. Only that question goes by name; nothing is taken from its answer.
  private SecureDirectoryStream<Path> lookInto(@Nullable Path relative) throws IOException {
    step("enter", relative == null ? ROOT : relative);
    if (relative == null) return held;
    var before = kept.get(relative);
    if (before != null) {
      if (before.key() != null && before.key().equals(named(relative))) return before.directory();
      kept.remove(relative);
      before.directory().close();
    }
    var directory = walk(held.newDirectoryStream(HERE, NOFOLLOW_LINKS), relative);
    try {
      kept.put(relative, new Kept(directory, fileKey(directory)));
    } catch (IOException | RuntimeException failure) {
      directory.close();
      throw failure;
    }
    if (kept.size() > MOST_KEPT) {
      var oldest = kept.values().iterator();
      var dropped = oldest.next();
      oldest.remove();
      dropped.directory().close();
    }
    return directory;
  }

  /// What the name leads to now, or null where that cannot be asked.
  private @Nullable Object named(Path relative) {
    try {
      return Files.readAttributes(root.resolve(relative), BasicFileAttributes.class, NOFOLLOW_LINKS)
          .fileKey();
    } catch (IOException unanswered) {
      return null;
    }
  }

  /// The names in the folder at `relative`, in the order the disk gives them.
  List<Path> names(Path relative) throws IOException {
    try (var directory = descend(relative)) {
      step("list", relative);
      var names = new ArrayList<Path>();
      for (var entry : directory) names.add(entry.getFileName());
      return names;
    } catch (DirectoryIteratorException failure) {
      throw failure.getCause();
    }
  }

  SeekableByteChannel open(
      Path relative, Set<? extends OpenOption> options, FileAttribute<?>... attributes)
      throws IOException {
    var parent = lookInto(relative.getParent());
    step(options.contains(WRITE) ? "write" : "open", relative);
    var channel = parent.newByteChannel(relative.getFileName(), options, attributes);
    if (options.contains(WRITE)) remember(parent, relative.getParent());
    return channel;
  }

  private SecureDirectoryStream<Path> descend(@Nullable Path relative) throws IOException {
    step("enter", relative == null ? ROOT : relative);
    return walk(held.newDirectoryStream(HERE, NOFOLLOW_LINKS), relative);
  }

  private static SecureDirectoryStream<Path> walk(
      SecureDirectoryStream<Path> dir, @Nullable Path relative) throws IOException {
    if (relative == null || relative.equals(ROOT)) return dir;
    try {
      var at = ROOT;
      for (var name : relative) {
        at = at.resolve(name);
        var next = child(dir, name, at);
        dir.close();
        dir = next;
      }
      return dir;
    } catch (IOException | RuntimeException e) {
      dir.close();
      throw e;
    }
  }

  private static SecureDirectoryStream<Path> child(
      SecureDirectoryStream<Path> parent, Path name, Path at) throws IOException {
    if (view(parent, name).readAttributes().isSymbolicLink()) throw new Swapped(at);
    return SecureDirectories.openChild(parent, name);
  }

  /// A link found where a folder belongs, by a check that walked to it itself.
  public static IOException swapped(Path folder) {
    return new Swapped(folder);
  }

  private static @Nullable WorldFolder heldAt(Path root) {
    return holding(root) ? HELD.get() : null;
  }

  private @Nullable Path relative(Path path) {
    Path relative;
    if (path.startsWith(root)) relative = root.relativize(path);
    else if (path.startsWith(real)) relative = real.relativize(path);
    else return null;
    // No caller asks for one, and following it would leave the folder by name.
    for (var name : relative)
      if (name.toString().equals(".."))
        throw new IllegalArgumentException("Path is outside the site.");
    return relative;
  }

  private static BasicFileAttributeView view(SecureDirectoryStream<Path> directory, Path name) {
    return Objects.requireNonNull(
        directory.getFileAttributeView(name, BasicFileAttributeView.class, NOFOLLOW_LINKS));
  }

  private static boolean exists(SecureDirectoryStream<Path> directory, Path name)
      throws IOException {
    try {
      view(directory, name).readAttributes();
      return true;
    } catch (NoSuchFileException absent) {
      return false;
    }
  }

  private static void deleteIfThere(Path root, Path folder) throws IOException {
    try {
      delete(root, folder, true);
    } catch (NoSuchFileException gone) {
      // The folder was renamed into place.
    }
  }

  private static @Nullable Object fileKey(SecureDirectoryStream<Path> directory)
      throws IOException {
    return Objects.requireNonNull(directory.getFileAttributeView(BasicFileAttributeView.class))
        .readAttributes()
        .fileKey();
  }

  private void remember(SecureDirectoryStream<Path> directory, @Nullable Path relative)
      throws IOException {
    var key = fileKey(directory);
    // The first folder found at the name, so one that replaces it during the action is noticed.
    if (key != null) filled.putIfAbsent(relative == null ? ROOT : relative, key);
  }

  /// A folder the action removes or renames is expected not to be at its name afterwards.
  private void forget(Path folder) {
    filled.keySet().removeIf(path -> path.startsWith(folder));
  }

  private static void step(String operation, Path relative) {
    if (STEPS.isBound()) STEPS.get().accept(operation + " " + SitePath.slashed(relative));
  }
}
