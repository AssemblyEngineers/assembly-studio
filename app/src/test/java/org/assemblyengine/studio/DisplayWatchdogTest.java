package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DisplayWatchdogTest {
  @Test
  void aBlockedEventThreadCannotKeepTheTestWorkerAlive(@TempDir Path temp) throws Exception {
    var log = temp.resolve("worker.log");
    var worker =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true",
                "-cp",
                System.getProperty("studio.test.classpath"),
                StuckWorker.class.getName())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    try {
      assertTrue(worker.waitFor(15, TimeUnit.SECONDS), "Worker did not terminate");
      var report = Files.readString(log);
      assertEquals(1, worker.exitValue(), report);
      assertTrue(report.contains("Dialogs: [Converted world]"), report);
      assertTrue(report.contains("AWT-EventQueue"), report);
      assertTrue(report.contains("stuck test"), report);
    } finally {
      worker.destroyForcibly();
    }
  }

  public static final class StuckWorker {
    public static void main(String[] args) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        DisplayWatchdog.start("stuck test", Duration.ofMillis(200), () -> "[Converted world]");
        try {
          new CountDownLatch(1).await();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
      });
    }
  }
}
