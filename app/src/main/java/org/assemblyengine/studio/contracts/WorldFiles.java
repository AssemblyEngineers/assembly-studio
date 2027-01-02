package org.assemblyengine.studio.contracts;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import java.util.stream.Stream;

/// The methods of [Files] that an action on a world uses. A path in the folder [WorldFolder] holds
/// is reached from that folder and follows no link. Every other path, and every path while nothing
/// is held, goes to [Files] unchanged.
public final class WorldFiles {
  private WorldFiles() {}

  public static <A extends BasicFileAttributes> A readAttributes(
      Path path, Class<A> type, LinkOption... options) throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) return Files.readAttributes(path, type, options);
    var folder = place.folder();
    if (type == PosixFileAttributes.class)
      return type.cast(
          folder.read(
              place.relative(),
              PosixFileAttributeView.class,
              PosixFileAttributeView::readAttributes));
    return type.cast(
        folder.read(
            place.relative(),
            BasicFileAttributeView.class,
            BasicFileAttributeView::readAttributes));
  }

  public static boolean exists(Path path, LinkOption... options) {
    if (WorldFolder.place(path) == null) return Files.exists(path, options);
    try {
      entry(path);
      return true;
    } catch (IOException unknown) {
      return false;
    }
  }

  public static boolean notExists(Path path, LinkOption... options) {
    if (WorldFolder.place(path) == null) return Files.notExists(path, options);
    try {
      entry(path);
      return false;
    } catch (NoSuchFileException absent) {
      return true;
    } catch (IOException unknown) {
      return false;
    }
  }

  public static boolean isDirectory(Path path, LinkOption... options) {
    if (WorldFolder.place(path) == null) return Files.isDirectory(path, options);
    try {
      return entry(path).isDirectory();
    } catch (IOException unknown) {
      return false;
    }
  }

  public static boolean isRegularFile(Path path, LinkOption... options) {
    if (WorldFolder.place(path) == null) return Files.isRegularFile(path, options);
    try {
      return entry(path).isRegularFile();
    } catch (IOException unknown) {
      return false;
    }
  }

  public static boolean isSymbolicLink(Path path) {
    if (WorldFolder.place(path) == null) return Files.isSymbolicLink(path);
    try {
      return entry(path).isSymbolicLink();
    } catch (IOException unknown) {
      return false;
    }
  }

  /// The number of names the file at `path` has, as the `unix:nlink` attribute.
  public static Object linkCount(Path path) throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) return Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS);
    // The count can only be asked by name, so the answer must be about the held entry.
    var held = entry(path).fileKey();
    var named = Files.readAttributes(path, "unix:nlink,fileKey", NOFOLLOW_LINKS);
    if (!Objects.equals(held, named.get("fileKey"))) throw WorldFolder.swapped(place.relative());
    return Objects.requireNonNull(named.get("nlink"));
  }

  public static boolean isReadable(Path path) {
    return allows(path, Files::isReadable);
  }

  public static boolean isWritable(Path path) {
    return allows(path, Files::isWritable);
  }

  public static boolean isExecutable(Path path) {
    return allows(path, Files::isExecutable);
  }

  public static DirectoryStream<Path> newDirectoryStream(Path path) throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) return Files.newDirectoryStream(path);
    var entries =
        place.folder().names(place.relative()).stream().map(name -> path.resolve(name)).toList();
    return new DirectoryStream<>() {
      @Override
      public Iterator<Path> iterator() {
        return entries.iterator();
      }

      @Override
      public void close() {}
    };
  }

  public static Stream<Path> list(Path path) throws IOException {
    if (WorldFolder.place(path) == null) return Files.list(path);
    try (var entries = newDirectoryStream(path)) {
      var found = new ArrayList<Path>();
      entries.forEach(found::add);
      return found.stream();
    }
  }

  /// `path` and everything below it, each folder before what it holds.
  public static Stream<Path> walk(Path path) throws IOException {
    if (WorldFolder.place(path) == null) return Files.walk(path);
    var found = new ArrayList<Path>();
    var collect =
        new java.nio.file.SimpleFileVisitor<Path>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
            found.add(dir);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            found.add(file);
            return FileVisitResult.CONTINUE;
          }
        };
    walkFileTree(path, collect);
    return found.stream();
  }

  public static void walkFileTree(Path start, FileVisitor<? super Path> visitor)
      throws IOException {
    if (WorldFolder.place(start) == null) Files.walkFileTree(start, visitor);
    else visit(start, visitor);
  }

  public static InputStream newInputStream(Path path, LinkOption... options) throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) return Files.newInputStream(path, options);
    return Channels.newInputStream(
        place.folder().open(place.relative(), Set.of(READ, NOFOLLOW_LINKS)));
  }

  public static byte[] readAllBytes(Path path) throws IOException {
    if (WorldFolder.place(path) == null) return Files.readAllBytes(path);
    try (var in = newInputStream(path)) {
      return in.readAllBytes();
    }
  }

  /// Flushes the contents of a file to disk.
  static void force(Path file) throws IOException {
    var place = WorldFolder.place(file);
    try (var channel =
        place == null
            ? FileChannel.open(file, READ)
            : (FileChannel) place.folder().open(place.relative(), Set.of(READ, NOFOLLOW_LINKS))) {
      channel.force(true);
    }
  }

  /// Flushes the names in a folder to disk.
  static void forceFolder(Path folder) throws IOException {
    var place = WorldFolder.place(folder);
    if (place != null) WorldFolder.sync(place.folder().root(), place.relative());
    else
      try (var channel = FileChannel.open(folder, READ)) {
        channel.force(true);
      }
  }

  public static long copy(InputStream in, Path target, CopyOption... options) throws IOException {
    var place = WorldFolder.place(target);
    if (place == null) return Files.copy(in, target, options);
    if (Arrays.asList(options).contains(StandardCopyOption.REPLACE_EXISTING))
      deleteIfExists(target);
    try (var out =
        place.folder().open(place.relative(), Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS))) {
      return in.transferTo(Channels.newOutputStream(out));
    }
  }

  /// Copies a file with the permissions it has.
  public static void copy(Path source, Path target, CopyOption... options) throws IOException {
    var place = WorldFolder.place(target);
    if (place == null && WorldFolder.place(source) == null) {
      Files.copy(source, target, options);
      return;
    }
    var mode =
        PosixFilePermissions.asFileAttribute(
            readAttributes(source, PosixFileAttributes.class).permissions());
    if (Arrays.asList(options).contains(StandardCopyOption.REPLACE_EXISTING))
      deleteIfExists(target);
    var open = Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS);
    try (var in = newInputStream(source);
        var out =
            place == null
                ? Files.newByteChannel(target, open, mode)
                : place.folder().open(place.relative(), open, mode)) {
      in.transferTo(Channels.newOutputStream(out));
    }
  }

  public static Path createTempFile(Path folder, String prefix, String suffix) throws IOException {
    var place = WorldFolder.place(folder);
    if (place == null) return Files.createTempFile(folder, prefix, suffix);
    var mode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
    var file =
        folder.resolve(
            prefix + Long.toUnsignedString(ThreadLocalRandom.current().nextLong()) + suffix);
    // The name is 64 random bits, so a file already there is refused and not tried again.
    var created = place.relative().resolve(file.getFileName());
    place.folder().open(created, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS), mode).close();
    return file;
  }

  public static Path createDirectory(Path path) throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) return Files.createDirectory(path);
    WorldFolder.createFolder(place.folder().root(), place.relative(), ".studio-restore-");
    return path;
  }

  public static void createDirectories(Path path) throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) {
      Files.createDirectories(path);
      return;
    }
    var at = place.folder().root();
    var below = Path.of("");
    for (var name : place.relative()) {
      at = at.resolve(name);
      below = below.resolve(name);
      if (name.toString().isEmpty()) continue;
      try {
        var there = entry(at);
        if (there.isSymbolicLink()) throw WorldFolder.swapped(below);
        if (!there.isDirectory()) throw new FileAlreadyExistsException(at.toString());
      } catch (NoSuchFileException absent) {
        createDirectory(at);
      }
    }
  }

  public static void delete(Path path) throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) Files.delete(path);
    else WorldFolder.delete(place.folder().root(), place.relative(), entry(path).isDirectory());
  }

  public static boolean deleteIfExists(Path path) throws IOException {
    if (WorldFolder.place(path) == null) return Files.deleteIfExists(path);
    try {
      delete(path);
      return true;
    } catch (NoSuchFileException absent) {
      return false;
    }
  }

  public static void move(Path source, Path target, CopyOption... options) throws IOException {
    var from = WorldFolder.place(source);
    var to = WorldFolder.place(target);
    if (from == null && to == null) {
      Files.move(source, target, options);
      return;
    }
    if (from == null || to == null)
      throw new AtomicMoveNotSupportedException(
          source.toString(), target.toString(), "A rename stays in the folder that is held.");
    var given = Arrays.asList(options);
    if (!given.contains(StandardCopyOption.ATOMIC_MOVE)
        && !given.contains(StandardCopyOption.REPLACE_EXISTING)
        && exists(target, NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(target.toString());
    WorldFolder.rename(from.folder().root(), from.relative(), to.relative());
  }

  public static void setPosixFilePermissions(Path path, Set<PosixFilePermission> permissions)
      throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) Files.setPosixFilePermissions(path, permissions);
    else
      place
          .folder()
          .read(
              place.relative(),
              PosixFileAttributeView.class,
              view -> {
                view.setPermissions(permissions);
                return view;
              });
  }

  /// The real path of `path`. In a held folder each name is spelled as its folder lists it, and a
  /// link is refused, not followed.
  public static Path toRealPath(Path path) throws IOException {
    var place = WorldFolder.place(path);
    if (place == null) return path.toRealPath();
    var at = place.folder().real();
    var below = Path.of("");
    for (var name : place.relative()) {
      if (name.toString().isEmpty()) continue;
      var found = entry(at.resolve(name));
      below = below.resolve(name);
      if (found.isSymbolicLink()) throw WorldFolder.swapped(below);
      at = at.resolve(spelled(at, name, found.fileKey()));
    }
    return at;
  }

  private static Path spelled(Path folder, Path name, Object key) throws IOException {
    var others = new ArrayList<Path>();
    try (var entries = newDirectoryStream(folder)) {
      for (var entry : entries) {
        var listed = Objects.requireNonNull(entry.getFileName());
        if (listed.toString().equals(name.toString())) return listed;
        others.add(entry);
      }
    }
    // Only a file system that reads two spellings as one entry gets this far.
    for (var other : others)
      if (key.equals(entry(other).fileKey())) return Objects.requireNonNull(other.getFileName());
    throw new NoSuchFileException(folder.resolve(name).toString());
  }

  private static BasicFileAttributes entry(Path path) throws IOException {
    return readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
  }

  /// Permission can only be asked by name. When the name no longer leads to the held entry the
  /// answer is yes, and the operation that follows says what is wrong.
  private static boolean allows(Path path, Predicate<Path> access) {
    if (WorldFolder.place(path) == null) return access.test(path);
    Object held;
    try {
      held = entry(path).fileKey();
    } catch (IOException absent) {
      return false;
    }
    try {
      var named = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
      return !Objects.equals(held, named.fileKey()) || access.test(path);
    } catch (IOException moved) {
      return true;
    }
  }

  private static FileVisitResult visit(Path path, FileVisitor<? super Path> visitor)
      throws IOException {
    BasicFileAttributes attributes;
    var children = new ArrayList<Path>();
    try {
      attributes = entry(path);
      if (attributes.isDirectory())
        try (var entries = newDirectoryStream(path)) {
          entries.forEach(children::add);
        }
    } catch (IOException failure) {
      return visitor.visitFileFailed(path, failure);
    }
    if (!attributes.isDirectory()) return visitor.visitFile(path, attributes);
    var entered = visitor.preVisitDirectory(path, attributes);
    if (entered == FileVisitResult.SKIP_SUBTREE) return FileVisitResult.CONTINUE;
    if (entered != FileVisitResult.CONTINUE) return entered;
    return visitChildren(path, children, visitor);
  }

  private static FileVisitResult visitChildren(
      Path folder, List<Path> children, FileVisitor<? super Path> visitor) throws IOException {
    for (var child : children) {
      var result = visit(child, visitor);
      if (result == FileVisitResult.TERMINATE) return result;
      if (result == FileVisitResult.SKIP_SIBLINGS) break;
    }
    return visitor.postVisitDirectory(folder, null);
  }
}
