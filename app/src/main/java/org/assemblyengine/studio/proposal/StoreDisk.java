package org.assemblyengine.studio.proposal;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.SecureDirectories;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// Descriptor-relative operations below a trusted site root. Checking a real path and then
/// reopening it by name would allow a changed ancestor to redirect a copy or a restore.
final class StoreDisk {
  static final Path ROOT = Path.of("");
  final Path site;
  private final SiteWriteLock layout;

  StoreDisk(Path site) throws IOException {
    this(site, null);
  }

  StoreDisk(Path site, @Nullable WorldFormat world) throws IOException {
    this.site = site.toRealPath();
    layout = new SiteWriteLock(this.site, world);
  }

  SecureDirectoryStream<Path> directory(@Nullable Path path) throws IOException {
    DirectoryStream<Path> stream;
    try {
      stream = Files.newDirectoryStream(site);
    } catch (IOException failure) {
      throw new SitePath.ReadFailure(ROOT, true, failure);
    }
    if (!(stream instanceof SecureDirectoryStream<Path> dir)) {
      stream.close();
      throw new IOException("This filesystem cannot open the solver files safely.");
    }
    if (path == null || path.equals(ROOT)) return dir;
    try {
      for (var name : path) {
        var next = SecureDirectories.openChild(dir, name);
        dir.close();
        dir = next;
      }
      return dir;
    } catch (IOException | RuntimeException e) {
      dir.close();
      throw e;
    }
  }

  @Nullable BasicFileAttributes stat(Path path) throws IOException {
    var entry = SitePath.observe(site, path);
    return entry == null ? null : entry.attributes();
  }

  FileChannel channel(Path path, OpenOption... options) throws IOException {
    var set = new HashSet<OpenOption>(List.of(options));
    set.add(NOFOLLOW_LINKS);
    if (set.contains(WRITE)) layout.checkLayout();
    try (var d = directory(path.getParent())) {
      var opened = d.newByteChannel(path.getFileName(), set);
      if (opened instanceof FileChannel file) return file;
      opened.close();
      throw new IOException("The filesystem cannot sync solver files.");
    }
  }

  private SitePath.Observation regular(Path file) throws IOException {
    var observed = SitePath.observe(site, file);
    if (observed == null) throw new FileState(file + " is missing.");
    if (!observed.attributes().isRegularFile())
      throw new FileState("Expected a regular file: " + file);
    return observed;
  }

  @Nullable Long size(Path path) throws IOException {
    var observed = SitePath.observe(site, path);
    if (observed == null) return null;
    if (!observed.attributes().isRegularFile())
      throw new IOException("Expected a regular file: " + path);
    try (var ch = channel(path, READ)) {
      long size = ch.size();
      observed.verify();
      return size;
    }
  }

  byte[] read(Path file, int max) throws IOException {
    var observed = regular(file);
    try (var ch = channel(file, READ)) {
      long size = ch.size();
      if (size > max) throw new IOException("File too large: " + file);
      var input = Channels.newInputStream(ch);
      byte[] bytes = new byte[(int) size];
      if (input.readNBytes(bytes, 0, bytes.length) != bytes.length || input.read() != -1)
        throw new IOException("File changed: " + file);
      observed.verify();
      return bytes;
    }
  }

  static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  static String hash(byte[] bytes) {
    return fingerprint(digest().digest(bytes));
  }

  private static String fingerprint(byte[] hash) {
    return "sha256:" + HexFormat.of().formatHex(hash);
  }

  static final class FileState extends IOException {
    FileState(String reason) {
      super(reason);
    }
  }

  record Copy(long size, String digest) {}

  Copy copy(Path source, @Nullable Path to, long max) throws IOException {
    var digest = digest();
    long size = 0;
    var observed = regular(source);
    try (var in = channel(source, READ);
        var out = to == null ? null : channel(to, WRITE, CREATE_NEW)) {
      if (in.size() > max) throw new FileState("File too large: " + source);
      var buffer = ByteBuffer.allocate(32768);
      while (in.read(buffer) != -1) {
        buffer.flip();
        size += buffer.remaining();
        if (size > max) throw new IOException("File too large: " + source);
        digest.update(buffer);
        if (out != null) {
          buffer.rewind();
          while (buffer.hasRemaining()) out.write(buffer);
        }
        buffer.clear();
      }
      observed.verify();
      if (out != null) out.force(true);
    }
    return new Copy(size, fingerprint(digest.digest()));
  }

  void write(Path path, byte[] bytes) throws IOException {
    try (var ch = channel(path, CREATE_NEW, WRITE)) {
      var buf = ByteBuffer.wrap(bytes);
      while (buf.hasRemaining()) ch.write(buf);
      ch.force(true);
    }
  }

  /// Gives a staged copy the permissions of the file it is to replace, so that accepting a result
  /// does not widen or narrow who may read it.
  void keepPermissions(Path of, Path copy) throws IOException {
    layout.checkLayout();
    var view = Files.getFileAttributeView(site.resolve(of), PosixFileAttributeView.class);
    if (view == null) return;
    var permissions = view.readAttributes().permissions();
    Files.setPosixFilePermissions(site.resolve(copy), permissions);
  }

  void sync(@Nullable Path dir) throws IOException {
    try (var d = directory(dir);
        var channel = d.newByteChannel(Path.of("."), Set.of(READ, NOFOLLOW_LINKS))) {
      if (!(channel instanceof FileChannel f))
        throw new IOException("Cannot sync the site directory.");
      f.force(true);
    }
  }

  Path temporaryDirectory() throws IOException {
    layout.checkLayout();
    return Files.createTempDirectory(site, ".solver-accept-").getFileName();
  }

  /// The nearest folder above `file` that is there, when this account can't write to it, or null.
  @Nullable Path unwritableFolder(Path file) {
    var folder = file.getParent();
    while (folder != null && !Files.exists(site.resolve(folder), NOFOLLOW_LINKS))
      folder = folder.getParent();
    if (folder == null) return Files.isWritable(site) ? null : ROOT;
    return Files.isWritable(site.resolve(folder)) ? null : folder;
  }

  void mkdir(Path path) throws IOException {
    // SecureDirectoryStream has no mkdirat. Create the folder inside a private directory at the
    // trusted root, where it gets the mode any new folder gets, and install it using the
    // already-open destination directory descriptor.
    var temp = temporaryDirectory();
    var made = temp.resolve("folder");
    try {
      Files.createDirectory(site.resolve(made));
      move(made, path);
    } finally {
      delete(made, true);
      delete(temp, true);
    }
  }

  void move(Path old, Path dest) throws IOException {
    layout.checkLayout();
    SitePath.requireWritable(site, dest);
    try (var src = directory(old.getParent());
        var dst = directory(dest.getParent())) {
      src.move(old.getFileName(), dst, dest.getFileName());
    }
    sync(dest.getParent());
    if (!Objects.equals(old.getParent(), dest.getParent())) sync(old.getParent());
  }

  void delete(Path path, boolean directory) throws IOException {
    layout.checkLayout();
    SitePath.requireWritable(site, path);
    try (var d = directory(path.getParent())) {
      if (directory) d.deleteDirectory(path.getFileName());
      else d.deleteFile(path.getFileName());
    } catch (NoSuchFileException absent) {
      return;
    }
    sync(path.getParent());
  }

  void removeWork(Path dir) throws IOException {
    if (stat(dir) == null) return;
    layout.checkLayout();
    try (var d = directory(dir)) {
      for (var f : d) d.deleteFile(f.getFileName());
    }
    delete(dir, true);
  }
}
