package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.extensions.StandInComponent;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The preview's tool palette and the profile chart, with one module's tools and with two's.
@Timeout(60)
class ProfilePaletteTest {
  private static final String FIRST = "fixture.test";
  private static final String SECOND = "fixture.aaa";

  @TempDir Path temporary;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void nothingLiesOverTheChartAndThePalettesCommandsStillRun(boolean twoModules) throws Exception {
    var standIns = new StandIns();
    standIns.loadModule.set((name, fingerprint) -> true);
    Path site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    if (twoModules) StandInComponent.pin(site, SECOND, List.of(FIRST));
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    var view = ExtensionUiFixture.openSite(site, preferences, Theme.DARK, null, standIns).view();
    try {
      var commands = new ArrayList<String>();
      commands.add(ExtensionPresentation.actionId(FIRST, "greet"));
      if (twoModules) commands.add(ExtensionPresentation.actionId(SECOND, "measure"));
      edt(() -> {
        view.setSize(1280, 800);
        layout(view);
        for (var id : commands) assertTrue(clickable(view, button(view, id)), id);
        view.run("scene.mode-profile");
        return null;
      });
      edt(() -> {
        layout(view);
        assertTrue(
            view.view3dPane().readoutText().contains("4 markers."),
            view.view3dPane().readoutText());
        assertNothingOver(view, (JComponent) named(view.view3dPane(), "profileChart"));
        for (var id : commands) {
          assertFalse(clickable(view, button(view, id)), id);
          assertFalse(traversable(view, button(view, id)), id);
          assertNull(view.unavailableReason(id), id);
          assertTrue(view.siteActions().has(id), id);
        }
        view.run(commands.getFirst());
        var activity = (JLabel) named(view.elementInspector(), "fixture.test.activity");
        assertEquals("Action invocations: 1", activity.getText());
        assertCentered(view, (JComponent) named(view.view3dPane(), "elementPickBanner"));
        view.run("scene.mode-3d");
        layout(view);
        for (var id : commands) assertTrue(clickable(view, button(view, id)), id);
        return null;
      });
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static Component button(WorkspaceView view, String id) {
    var button = named(view.view3dPane(), "extension-action-" + id);
    assertNotNull(button, id);
    return button;
  }

  private static boolean clickable(Container root, Component component) {
    var at =
        SwingUtilities.convertPoint(
            component, component.getWidth() / 2, component.getHeight() / 2, root);
    var hit = SwingUtilities.getDeepestComponentAt(root, at.x, at.y);
    return hit != null && SwingUtilities.isDescendingFrom(hit, component);
  }

  /// Whether Tab could stop on `component`, which Swing allows while every part above it is
  /// visible.
  private static boolean traversable(Container root, Component component) {
    for (var part = component; part != root; part = part.getParent())
      if (!part.isVisible()) return false;
    return true;
  }

  /// A bar over the canvas keeps no room for a palette that is not there.
  private static void assertCentered(Container root, JComponent bar) {
    bar.setVisible(true);
    layout(root);
    var canvas = bar.getParent();
    assertEquals(canvas.getWidth() / 2, bar.getX() + bar.getWidth() / 2, 1);
    bar.setVisible(false);
  }

  /// Every place on the chart reaches the chart, so its legend, its axis and each marker can be
  /// seen and picked wherever the data puts them.
  private static void assertNothingOver(Container root, JComponent chart) {
    assertNotNull(chart);
    assertTrue(chart.getWidth() > 0 && chart.getHeight() > 0, "the chart was laid out");
    for (int y = 1; y < chart.getHeight(); y += 8) {
      for (int x = 1; x < chart.getWidth(); x += 8) {
        var at = SwingUtilities.convertPoint(chart, x, y, root);
        var hit = SwingUtilities.getDeepestComponentAt(root, at.x, at.y);
        int column = x;
        int row = y;
        assertTrue(hit == chart, () -> "over the chart at " + column + ", " + row + " lies " + hit);
      }
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
