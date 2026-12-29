package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.json.Json;

/// Identifies the files used by a managed Engine launch. Called by filesystem checks off the EDT.
final class EngineFingerprint {
  private static final String INSTALLED = ".installed";
  private static final String CANDIDATE = "candidate.json";
  private static final int MAX_INSTALL_MARKER = 64 * 1024;
  private static final int MAX_ENTRIES = 4096;
  private static final long MAX_BYTES = 1024L * 1024 * 1024;

  private EngineFingerprint() {}

  static byte[] capture(Path executable, byte[] launcher) throws IOException {
    // The program is a file named by an absolute path, so a folder holds it.
    var root = Objects.requireNonNull(executable.getParent());
    boolean released = released(launcher);
    // The installer and candidate builder use this launcher layout. An external launcher may
    // have an unrelated candidate.json or lib directory beside it.
    if (!released && !managed(executable, launcher)) {
      return sha256().digest(launcher);
    }

    var inventory = new Inventory(root);
    inventory.digest.update("Studio managed Engine runtime\0".getBytes(StandardCharsets.UTF_8));
    inventory.digest.update(sha256().digest(launcher));
    if (exists(root.resolve(INSTALLED))) inventory.file(root.resolve(INSTALLED));
    if (exists(root.resolve(CANDIDATE))) inventory.file(root.resolve(CANDIDATE));

    // The launcher of a released engine hands over to this one, which holds the Java command.
    if (released) inventory.file(root.resolve("libexec/ae-java"));

    var jdk = root.resolve("jdk");
    requireDirectory(jdk);
    var java = jdk.resolve("bin/java");
    requireDirectory(Objects.requireNonNull(java.getParent()));
    if (!Files.isExecutable(java)) throw new IOException("Engine Java launcher is unavailable.");
    inventory.file(java);
    var javaLib = jdk.resolve("lib");
    requireDirectory(javaLib);
    if (!Files.isRegularFile(javaLib.resolve("modules"), LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Engine Java module image is unavailable.");
    }
    inventory.tree(root.resolve("lib"));
    inventory.tree(javaLib);
    if (exists(jdk.resolve("conf"))) inventory.tree(jdk.resolve("conf"));
    return inventory.digest.digest();
  }

  /// Whether this is the launcher of an engine downloaded from a release, or inside the Mac app.
  private static boolean released(byte[] launcher) {
    return new String(launcher, StandardCharsets.UTF_8)
        .contains("exec \"$root/libexec/ae-java\" \"$root/jdk/bin/java\" \"$root/lib\" \"$@\"");
  }

  private static boolean managed(Path executable, byte[] launcher) throws IOException {
    if (launcher.length >= 2 && launcher[0] == '#' && launcher[1] == '!') {
      var script = new String(launcher, StandardCharsets.UTF_8);
      if (script.contains("exec \"$root/jdk/bin/java\" \"$@\"") && script.contains("$root/lib/")) {
        return true;
      }
    }
    // A marker alone only identifies the install's standard entry point.
    return executable.getFileName().toString().equals(Engine.EXECUTABLE)
        && installedMarker(Objects.requireNonNull(executable.getParent()).resolve(INSTALLED));
  }

  private static boolean installedMarker(Path marker) throws IOException {
    if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) return false;
    try (var input =
        Files.newInputStream(marker, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
      byte[] bytes = input.readNBytes(MAX_INSTALL_MARKER + 1);
      if (bytes.length > MAX_INSTALL_MARKER) return false;
      return Json.parse(new String(bytes, StandardCharsets.UTF_8)) instanceof Map<?, ?> record
          && record.get("revision") instanceof String revision
          && revision.matches("[0-9a-f]{40}")
          && record.get("jars") instanceof List<?> jars
          && !jars.isEmpty();
    } catch (IllegalArgumentException unrelated) {
      return false;
    }
  }

  private static boolean exists(Path path) {
    return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
  }

  private static void requireDirectory(Path path) throws IOException {
    if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Engine runtime directory is unavailable.");
    }
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private static final class Inventory {
    private final Path root;
    private final MessageDigest digest = sha256();
    private final byte[] buffer = new byte[64 * 1024];
    private long bytes;

    Inventory(Path root) {
      this.root = root;
    }

    void tree(Path directory) throws IOException {
      requireDirectory(directory);
      List<Path> entries;
      try (var paths = Files.walk(directory)) {
        entries = paths.limit(MAX_ENTRIES + 1L).sorted().toList();
      } catch (UncheckedIOException failure) {
        throw failure.getCause();
      }
      if (entries.size() > MAX_ENTRIES) throw new IOException("Engine runtime has too many files.");
      for (var entry : entries) {
        if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) file(entry);
      }
    }

    void file(Path path) throws IOException {
      if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Engine runtime member is unavailable.");
      }
      var content = sha256();
      try (var input =
          Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
        for (int count; (count = input.read(buffer)) != -1; ) {
          bytes += count;
          if (bytes > MAX_BYTES) throw new IOException("Engine runtime exceeds the review limit.");
          content.update(buffer, 0, count);
        }
      }
      digest.update(root.relativize(path).toString().getBytes(StandardCharsets.UTF_8));
      digest.update((byte) 0);
      digest.update(content.digest());
    }
  }
}
