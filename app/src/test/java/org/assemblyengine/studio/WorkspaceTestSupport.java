package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.workspace.WorkspaceView;

public final class WorkspaceTestSupport {
  private WorkspaceTestSupport() {}

  public static void awaitLoaded(WorkspaceView view) throws Exception {
    var loaded = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      view.onStateChanged(() -> {
        if (!view.loading()) loaded.countDown();
      });
      if (!view.loading()) loaded.countDown();
    });
    assertTrue(loaded.await(10, TimeUnit.SECONDS), "workspace loading timed out");
  }

  public static <T extends Component> T component(Component root, Class<T> type) {
    var pending = new ArrayDeque<Component>();
    pending.add(root);
    while (!pending.isEmpty()) {
      var next = pending.removeFirst();
      if (type.isInstance(next)) return type.cast(next);
      if (next instanceof Container container) {
        for (var child : container.getComponents()) pending.addLast(child);
      }
    }
    throw new AssertionError("Missing component " + type.getSimpleName());
  }

  /// A copy of the demo site `name` in `temporary`, for a test that changes its files. The demo's
  /// recordings are read from beside the site's folder, so they are linked as they are and only the
  /// site is copied.
  public static java.nio.file.Path copyDemoSite(java.nio.file.Path temporary, String name)
      throws java.io.IOException {
    var demo =
        java.nio.file.Path.of(System.getProperty("studio.root", "."))
            .resolve("demo")
            .toAbsolutePath()
            .normalize();
    try (var entries = java.nio.file.Files.list(demo)) {
      for (var entry : entries.toList())
        if (!entry.getFileName().toString().equals("sites"))
          java.nio.file.Files.createSymbolicLink(
              temporary.resolve(entry.getFileName().toString()), entry);
    }
    var source = demo.resolve("sites").resolve(name);
    var copy = temporary.resolve("sites").resolve(name);
    try (var files = java.nio.file.Files.walk(source)) {
      for (var file : files.toList()) {
        var target = copy.resolve(source.relativize(file).toString());
        if (java.nio.file.Files.isDirectory(file)) java.nio.file.Files.createDirectories(target);
        else java.nio.file.Files.copy(file, target);
      }
    }
    return copy;
  }
}
