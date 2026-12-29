package org.assemblyengine.studio;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.jspecify.annotations.Nullable;

/// A working copy of the supplied example, owned by this Studio session.
///
/// The recorded workspace uses the ordinary editor, including Save. Copying only the reviewed
/// inventory lets it do that without changing the distributed files or opening a developer's other
/// data. The copy keeps the relative paths that the recorded services use.
final class ExampleSite {
  private static final Path ROOT = Path.of("starter");
  private static final Path SITE = Path.of("sites", "pavilion");
  private static final Path DESIGN = Path.of("pavilion.ae");
  private final Path applicationRoot;
  private @Nullable Path workingCopy;

  ExampleSite(Path applicationRoot) {
    this.applicationRoot = applicationRoot;
  }

  Path sourceSite() {
    return applicationRoot.resolve("demo").resolve(ROOT).resolve(SITE);
  }

  /// The copy is published only once it can be opened. Call on the site-opening worker.
  synchronized DemoSite open() throws IOException {
    if (workingCopy != null) return openCopy(workingCopy);
    var source = applicationRoot.toRealPath().resolve("demo");
    var copy = Files.createTempDirectory("assembly-studio-example-").toRealPath();
    try {
      for (var file : inventory()) copyFile(source, copy, file);
      var opened = openCopy(copy);
      Runtime.getRuntime()
          .addShutdownHook(new Thread(() -> discard(copy), "studio-example-cleanup"));
      workingCopy = copy;
      return opened;
    } finally {
      if (workingCopy == null) discard(copy);
    }
  }

  private static DemoSite openCopy(Path copy) throws IOException {
    return DemoSite.openSample(copy.resolve(ROOT).resolve(SITE), DESIGN);
  }

  static List<String> inventory() throws IOException {
    try (var stream = ExampleSite.class.getResourceAsStream("example-files.txt")) {
      if (stream == null) throw new IOException("The example file list is missing.");
      try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
        return reader.lines().filter(line -> !line.isBlank() && !line.startsWith("#")).toList();
      }
    }
  }

  private static void copyFile(Path source, Path copy, String file) throws IOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    var from = source.resolve(file);
    if (!Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS) || !from.toRealPath().equals(from))
      throw new IOException("Missing example file: " + file);
    var to = copy.resolve(file);
    Files.createDirectories(to.getParent());
    try (var contents = Files.newInputStream(from, LinkOption.NOFOLLOW_LINKS)) {
      Files.copy(contents, to);
    }
  }

  private static void discard(Path copy) {
    try (var files = Files.walk(copy)) {
      for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
    } catch (IOException | UncheckedIOException failure) {
      StudioDiagnostics.record("example cleanup failed type=" + failure.getClass().getSimpleName());
    }
  }
}
