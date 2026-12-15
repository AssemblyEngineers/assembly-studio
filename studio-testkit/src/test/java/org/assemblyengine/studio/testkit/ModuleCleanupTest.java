package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ModuleCleanupTest {
  private enum FailurePoint {
    START,
    FACTORY,
    SECOND_THEME,
    CLOSE
  }

  @ParameterizedTest
  @EnumSource(FailurePoint.class)
  void failedCaptureReleasesHandlesAndRestoresSwingDefaults(
      FailurePoint point, @TempDir Path directory) {
    Edt.call(() -> {
      var module = new FailingModule(point);
      var panel = new Color(20, 40, 60);
      var button = new Color(30, 60, 90);
      var previousPanel = UIManager.put("Panel.background", panel);
      var previousButton = UIManager.put("Button.foreground", button);
      var previousLabel = UIManager.put("Label.foreground", null);
      UIDefaults.ActiveValue font = defaults -> defaults.getFont("Panel.font");
      var previousFont = UIManager.put("Tree.font", font);
      var lookAndFeel = UIManager.getLookAndFeelDefaults();
      var inherited = new Color(40, 80, 120);
      try {
        var failure =
            assertThrows(
                IllegalStateException.class,
                () -> PaneScreenshots.paint(module, "pane", directory));
        if (point == FailurePoint.CLOSE) {
          assertSame(module.closeFailure, failure);
          assertEquals(List.of(module.releaseFailure), List.of(failure.getSuppressed()));
        } else {
          assertSame(module.captureFailure, failure);
          assertEquals(
              List.of(module.closeFailure, module.releaseFailure),
              List.of(failure.getSuppressed()));
        }
        assertEquals(List.of("module", "first profile", "second profile"), module.released);
        assertTrue(module.context.outstandingRegistrations().isEmpty());
        assertSame(panel, UIManager.get("Panel.background"));
        assertSame(button, UIManager.get("Button.foreground"));
        assertSame(font, UIManager.put("Tree.font", null));
        var oldInherited = lookAndFeel.put("Label.foreground", inherited);
        try {
          assertSame(inherited, UIManager.get("Label.foreground"));
        } finally {
          lookAndFeel.put("Label.foreground", oldInherited);
        }
        if (point == FailurePoint.SECOND_THEME) {
          assertTrue(Files.isRegularFile(directory.resolve("pane-dark.png")));
        }
      } finally {
        UIManager.put("Panel.background", previousPanel);
        UIManager.put("Button.foreground", previousButton);
        UIManager.put("Label.foreground", previousLabel);
        UIManager.put("Tree.font", previousFont);
      }
      return null;
    });
  }

  @Test
  void pngWriteFailureKeepsCleanupFailures(@TempDir Path directory) throws IOException {
    var blocked = Files.createDirectory(directory.resolve("pane-dark.png"));
    Files.createFile(blocked.resolve("existing"));
    var module = new FailingModule(FailurePoint.CLOSE);

    var failure =
        assertThrows(IOException.class, () -> PaneScreenshots.paint(module, "pane", directory));

    assertEquals(
        List.of(module.closeFailure, module.releaseFailure), List.of(failure.getSuppressed()));
    assertEquals(List.of("module", "first profile", "second profile"), module.released);
    assertTrue(module.context.outstandingRegistrations().isEmpty());
  }

  @Test
  void failedLifecycleCheckKeepsStartupFailureAndCompletesCleanup() {
    var module = new FailingModule(FailurePoint.START);
    module.closeFailure = module.captureFailure;
    var failure =
        assertThrows(
            IllegalStateException.class, () -> StudioModuleChecks.assertClosesCleanly(module));
    assertSame(module.captureFailure, failure);
    assertEquals(List.of(module.releaseFailure), List.of(failure.getSuppressed()));
    assertEquals(List.of("module", "first profile", "second profile"), module.released);
    assertTrue(module.context.outstandingRegistrations().isEmpty());
  }

  @Test
  void successfulLifecycleCheckExercisesRepeatedModuleClose() {
    var released = new ArrayList<String>();
    StudioModuleChecks.assertClosesCleanly(
        new StudioModule() {
          private Registration profile;

          @Override
          public void start(StudioContext context) {
            profile = context.profile("profile", new ReleaseProbe(() -> released.add("profile")));
          }

          @Override
          public void close() {
            released.add("module");
            profile.close();
          }
        });
    assertEquals(List.of("module", "profile", "module"), released);
  }

  private static final class FailingModule implements StudioModule {
    private final FailurePoint point;
    private final IllegalStateException captureFailure = new IllegalStateException("capture");
    private IllegalStateException closeFailure = new IllegalStateException("module close");
    private final AssertionError releaseFailure = new AssertionError("profile release");
    private final List<String> released = new ArrayList<>();
    private FakeStudioContext context;
    private Registration pane;

    FailingModule(FailurePoint point) {
      this.point = point;
    }

    @Override
    public void start(StudioContext context) {
      this.context = (FakeStudioContext) context;
      context.profile(
          "first",
          new ReleaseProbe(() -> {
            released.add("first profile");
            throw releaseFailure;
          }));
      context.profile("second", new ReleaseProbe(() -> released.add("second profile")));
      pane = context.pane(new Contributions.Pane("pane", "Pane", "right", this::content));
      if (point == FailurePoint.START) throw captureFailure;
    }

    private JPanel content() {
      if (point == FailurePoint.FACTORY) throw captureFailure;
      return new JPanel() {
        private int prints;

        @Override
        public void print(Graphics graphics) {
          if (++prints == 2 && point == FailurePoint.SECOND_THEME) throw captureFailure;
          super.print(graphics);
        }
      };
    }

    @Override
    public void close() {
      released.add("module");
      pane.close();
      throw closeFailure;
    }
  }

  private record ReleaseProbe(Registration release) implements ProfileSource {
    @Override
    public List<Line> lines() {
      return List.of();
    }

    @Override
    public Registration listen(Runnable changed) {
      return release;
    }
  }
}
