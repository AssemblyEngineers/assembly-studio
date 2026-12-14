package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ExtensionSessionFailureTest {
  private static final String STUDIO_JAR = "META-INF/assembly/studio.jar";
  private static final String STUDIO_CLASS = "fixture/test/studio/Studio.class";

  private enum FailurePoint {
    CONSTRUCTION,
    STARTUP,
    MOUNT
  }

  @ParameterizedTest
  @EnumSource(FailurePoint.class)
  void rollsBackOnlyTheLifecycleStepsReached(FailurePoint point, @TempDir Path temporary)
      throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    if (point == FailurePoint.CONSTRUCTION) {
      var component = ExtensionFixtures.component(site);
      component.put(STUDIO_JAR, ExtensionFixtures.archive(Map.of(STUDIO_CLASS, new byte[] {0})));
      ExtensionFixtures.pin(site, component);
    }
    var host = new FailingHost(site, point);
    var session =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var opened =
              new ExtensionSession(
                  site,
                  temporary.resolve("state"),
                  host,
                  (name, fingerprint) -> true,
                  host.notices::add,
                  host.notices::add);
          opened.start();
          return opened;
        });
    try {
      session.ready().get(10, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(session.loadedModules().isEmpty());
        assertTrue(host.services.closed);
        assertTrue(host.context.actions().isEmpty());
        assertEquals(
            switch (point) {
              case CONSTRUCTION -> List.of();
              case STARTUP -> List.of("unmount");
              case MOUNT -> List.of("mount", "unmount", "selection removed");
            },
            host.events);
        assertEquals(1, host.notices.size());
        String operation = point == FailurePoint.STARTUP ? "startup" : "construction";
        assertTrue(host.notices.getFirst().details().startsWith("Studio module " + operation));
        if (point == FailurePoint.MOUNT) {
          assertEquals("Studio module started", host.statusAtUnmount);
          assertEquals("Studio module closed", host.status.getText());
        }
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(session::close);
    }
  }

  private static final class FailingHost implements ExtensionSession.Host, Workspace.Selection {
    private final Path site;
    private final FailurePoint point;
    private final TestModuleServices services = new TestModuleServices();
    private final List<String> events = new ArrayList<>();
    private final List<Notice> notices = new ArrayList<>();
    private ModuleContext context;
    private JLabel status;
    private String statusAtUnmount;

    private FailingHost(Path site, FailurePoint point) {
      this.site = site;
      this.point = point;
    }

    @Override
    public ModuleContext createContext(String componentId) {
      context =
          new ModuleContext(site, this, new UnusedCamera(), services.bindings(), notices::add);
      return context;
    }

    @Override
    public Workspace.Selected current() {
      if (point == FailurePoint.STARTUP) throw new IllegalStateException("selection failed");
      return new Workspace.Selected(List.of());
    }

    @Override
    public Registration listen(Consumer<Workspace.Selected> listener) {
      return () -> events.add("selection removed");
    }

    @Override
    public void started(ExtensionSession.LoadedModule module) {
      events.add("mount");
      var pane = (Container) module.context().panes().getFirst().content().get();
      status = (JLabel) pane.getComponent(0);
      throw new IllegalStateException("host mount failed");
    }

    @Override
    public void stopped(ExtensionSession.LoadedModule module) {
      events.add("unmount");
      if (status != null) statusAtUnmount = status.getText();
    }

    @Override
    public void loadNotices(List<Notice> notices) {
      this.notices.addAll(notices);
    }
  }

  private static final class UnusedCamera implements Workspace.Camera {
    @Override
    public Workspace.CameraPlace current() {
      throw new AssertionError("Unexpected camera read");
    }

    @Override
    public Registration listen(Consumer<Workspace.CameraPlace> listener) {
      throw new AssertionError("Unexpected camera listener");
    }

    @Override
    public void requestMove(Workspace.CameraPlace place) {
      throw new AssertionError("Unexpected camera move");
    }
  }

  private static <T> T edt(Callable<T> callback) throws Exception {
    var task = new FutureTask<>(callback);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
