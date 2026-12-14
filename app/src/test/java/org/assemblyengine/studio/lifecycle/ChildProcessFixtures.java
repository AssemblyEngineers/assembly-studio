package org.assemblyengine.studio.lifecycle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.cli.ProcessFixture;

/// Starts the shared process fixture as a real child JVM and waits for it to be ready.
final class ChildProcessFixtures {
  private ChildProcessFixtures() {}

  /// Starts a fixture mode; its output is discarded so a full pipe can never stall it.
  static Process start(String mode, String... arguments) throws IOException {
    var command = new ArrayList<String>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-cp");
    command.add(classPath());
    command.add(ProcessFixture.class.getName());
    command.add(mode);
    command.addAll(List.of(arguments));
    return new ProcessBuilder(command)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start();
  }

  /// The location of the compiled fixture, found the way the runner tests find it because the test
  /// worker's own class path is not the application class path.
  static String classPath() {
    return Path.of(
            java.net.URI.create(
                ProcessFixture.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toExternalForm()))
        .toString();
  }

  /// Starts a fixture mode that creates a marker file once it is running, and waits for it.
  static Process startReady(Path directory, String mode) throws IOException, InterruptedException {
    var marker = directory.resolve(mode + "-ready-" + System.nanoTime());
    var process = start(mode, marker.toString());
    awaitFile(marker);
    return process;
  }

  static void awaitFile(Path file) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!Files.exists(file)) {
      if (System.nanoTime() > deadline) throw new AssertionError("fixture never became ready");
      Thread.sleep(10);
    }
  }
}
