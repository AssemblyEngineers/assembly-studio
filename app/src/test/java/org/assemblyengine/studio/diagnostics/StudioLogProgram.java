package org.assemblyengine.studio.diagnostics;

import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import javax.swing.SwingUtilities;
import org.assemblyengine.logging.Logging;

/// A program that fails right after the log starts, on the main thread or on the event thread.
/// Before that, "prints" makes it print private details in every way that Studio's own code does.
final class StudioLogProgram {
  private StudioLogProgram() {}

  public static void main(String[] args) throws Exception {
    StudioLog.start();
    if (args[0].equals("prints")) print();
    if (args[0].equals("stalls")) stall();
    if (!args[0].equals("events")) throw new IllegalStateException("no first window");
    SwingUtilities.invokeLater(() -> {
      throw new IllegalStateException("no first window");
    });
    // The event thread has handled the failure once it runs a later event.
    SwingUtilities.invokeAndWait(() -> {});
    System.exit(0);
  }

  /// Holds the event thread once briefly and once long enough to be a freeze.
  private static void stall() throws Exception {
    StudioDiagnostics.start();
    StudioDiagnostics.observeEdt();
    hold(50);
    hold(4_000);
    // The watchdog looks every 100 ms.
    Thread.sleep(1_000);
    System.exit(0);
  }

  private static void hold(long millis) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        Thread.sleep(millis);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    });
  }

  private static void print() {
    var file = Path.of(System.getProperty("user.home"), "sites", "harbor");
    System.out.println("out " + file);
    System.err.println("err password=made-up-key");
    System.getLogger("program").log(Level.WARNING, "logger " + file, new IOException("in " + file));
    new IOException("trace " + file).printStackTrace();
    // The key is on the line after its name, also where a long text is written in several parts.
    new IOException("split token:\nmade-up-key").printStackTrace();
    for (int length = 8_100; length < 8_200; length++) {
      var failure = new IOException("x".repeat(length) + " token:\nmade-up-key");
      failure.printStackTrace();
      System.getLogger("program").log(Level.WARNING, "long", failure);
      // The end of a program waits only a second for the log, too short for all of this on a slow
      // machine.
      Logging.writeOut();
    }
    System.out.printf("number %d%n", 7);
    System.out.printf("token:%n%s%n", "made-up-key");
    System.out.println(8);
  }
}
