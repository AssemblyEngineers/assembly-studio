package org.assemblyengine.studio.diagnostics;

import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import javax.swing.SwingUtilities;

/// A program that fails right after the log starts, on the main thread or on the event thread.
/// Before that, "prints" makes it print private details in every way that Studio's own code does.
final class StudioLogProgram {
  private StudioLogProgram() {}

  public static void main(String[] args) throws Exception {
    StudioLog.start();
    if (args[0].equals("prints")) print();
    if (!args[0].equals("events")) throw new IllegalStateException("no first window");
    SwingUtilities.invokeLater(() -> {
      throw new IllegalStateException("no first window");
    });
    // The event thread has handled the failure once it runs a later event.
    SwingUtilities.invokeAndWait(() -> {});
    System.exit(0);
  }

  private static void print() {
    var file = Path.of(System.getProperty("user.home"), "sites", "harbor");
    System.out.println("out " + file);
    System.err.println("err password=made-up-key");
    System.getLogger("program").log(Level.WARNING, "logger " + file, new IOException("in " + file));
    new IOException("trace " + file).printStackTrace();
  }
}
