package org.assemblyengine.studio.diagnostics;

import javax.swing.SwingUtilities;

/// A program that fails right after the log starts, on the main thread or on the event thread.
final class StudioLogProgram {
  private StudioLogProgram() {}

  public static void main(String[] args) throws Exception {
    StudioLog.start();
    if (args[0].equals("main")) throw new IllegalStateException("no first window");
    SwingUtilities.invokeLater(() -> {
      throw new IllegalStateException("no first window");
    });
    // The event thread has handled the failure once it runs a later event.
    SwingUtilities.invokeAndWait(() -> {});
    System.exit(0);
  }
}
