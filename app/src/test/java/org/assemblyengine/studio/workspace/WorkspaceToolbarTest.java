package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class WorkspaceToolbarTest {
  @Test
  void toolbarStatesFitAndKeepWorkingControlsInAllThemes() throws Exception {
    var out = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(out);
    var states =
        List.of(
            List.of(CommandFlow.FETCH),
            List.<String>of(),
            List.of(CommandFlow.PLAN),
            List.of(CommandFlow.RENDER, CommandFlow.APPLY),
            List.of(CommandFlow.RENDER),
            List.<String>of());
    for (var theme : Theme.values())
      for (int width : new int[] {960, 1440})
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          var table = new JPanel(new GridLayout(states.size(), 1));
          for (var ids : states) addCheckedToolbarState(table, ids, width);
          table.setSize(width, table.getPreferredSize().height);
          layout(table);
          var image = new BufferedImage(width, table.getHeight(), BufferedImage.TYPE_INT_ARGB);
          var g = image.createGraphics();
          table.printAll(g);
          g.dispose();
          try {
            ImageIO.write(
                image,
                "png",
                out.resolve("toolbar-states-" + theme.id() + "-" + width + ".png").toFile());
          } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
          }
        });
  }

  private static void addCheckedToolbarState(JPanel table, List<String> ids, int width) {
    var invoked = new ArrayList<String>();
    var siteName = "A long site name with wide letters " + "界".repeat(40);
    var bar =
        new WorkspaceToolbar(
            siteName, WorkspaceToolbar.Mode.LOCAL, new ToolbarActions(ids, invoked));
    var saved = CommandFlowTest.SNAPSHOT;
    if (ids.isEmpty()) {
      bar.snapshot(null, null, true, false);
    } else if (!ids.contains(CommandFlow.FETCH)) {
      bar.snapshot(saved.digest(), saved, true, false);
    }
    table.add(bar);
    bar.setSize(width, bar.getPreferredSize().height);
    layout(bar);
    var site = button(bar, "workspaceSite");
    assertEquals(siteName, site.getToolTipText());
    assertTrue(site.getText().endsWith("…"));
    var visible = new ArrayList<String>();
    for (var child : bar.getComponents())
      if (child instanceof JButton button && button.isVisible()) {
        assertTrue(button.isEnabled() && button.isFocusable());
        assertTrue(
            button.getWidth() >= button.getPreferredSize().width
                && button.getX() + button.getWidth() <= width);
        button.doClick(0);
        visible.add((String) button.getClientProperty("studio.actionId"));
      }
    var expected = new ArrayList<>(List.of("file.choose-recent-site"));
    if (!ids.contains(CommandFlow.FETCH)) expected.add("site.snapshots");
    expected.addAll(ids);
    expected.addAll(List.of("app.palette", "app.settings"));
    assertEquals(expected, visible);
    assertEquals(expected, invoked);
    assertSiteAndSnapshotMenus(bar, saved);
  }

  private static void assertSiteAndSnapshotMenus(WorkspaceToolbar bar, StoredInputs.Stored saved) {
    var current = Path.of("/sites/active");
    var other = Path.of("/sites/other");
    var opened = new ArrayList<Path>();
    var menu = bar.siteMenu(List.of(current, other), current, opened::add);
    ((JMenuItem) menu.getComponent(1)).doClick(0);
    assertEquals(List.of(other), opened);
    assertEquals("Open site…", ((JMenuItem) menu.getComponent(3)).getText());
    assertEquals("New site from a server…", ((JMenuItem) menu.getComponent(4)).getText());
    var selected = new ArrayList<StoredInputs.Stored>();
    var snapshots = bar.snapshotMenu(List.of(saved), saved.digest(), selected::add);
    var row = (JRadioButtonMenuItem) snapshots.getComponent(0);
    assertTrue(row.isSelected());
    assertEquals(saved.digest(), row.getToolTipText());
    row.doClick(0);
    assertEquals(List.of(saved), selected);
    assertEquals("Fetch world…", ((JMenuItem) snapshots.getComponent(2)).getText());
    assertEquals("World snapshot details", ((JMenuItem) snapshots.getComponent(3)).getText());
  }

  @Test
  void viewportToolsKeepTheirColumnAndTheRunWidgetKeepsTheTitleBaseline() throws Exception {
    for (var theme : Theme.values()) {
      var bar =
          ExtensionUiFixture.edt(() -> {
            StudioTheme.install(theme);
            var toolbar = extensionToolbar(List.of(CommandFlow.PLAN));
            var saved = CommandFlowTest.SNAPSHOT;
            toolbar.snapshot(saved.digest(), saved, true, false);
            assertDrawingToolChanges(toolbar);
            assertToolColumn(toolbar.previewTools());
            assertRunWidgetAlignment(toolbar);
            return toolbar;
          });
      ReviewScreenshotTest.shoot(
          "toolbar-extension-states", theme, bar, new Dimension(1440, bar.getHeight()));
    }
  }

  private static void assertDrawingToolChanges(WorkspaceToolbar toolbar) {
    // Select alone is nothing to draw with, and a section command draws nothing.
    var toolChanges = new int[1];
    toolbar.onDrawingToolsChanged(() -> toolChanges[0]++);
    assertFalse(toolbar.hasDrawingTools());
    toolbar.extensionGroups(
        List.of(
            new WorkspaceToolbar.ExtensionGroup(
                "earthworks",
                "Earthworks",
                List.of(
                    new WorkspaceToolbar.ExtensionCommand(
                        "extension.test.section",
                        "Section",
                        "Cut a section.",
                        "area",
                        "X",
                        null)))));
    assertFalse(toolbar.hasDrawingTools());
    assertEquals(1, toolChanges[0]);
    toolbar.extensionGroups(List.of(drawingTools(() -> true)));
    assertTrue(toolbar.hasDrawingTools());
    assertEquals(2, toolChanges[0]);
  }

  private static void assertToolColumn(JComponent rail) {
    int width = rail.getPreferredSize().width;
    var grade = toolButton(rail, "extension.test.grade");
    var terrace = toolButton(rail, "extension.test.terrace");
    var slope = toolButton(rail, "extension.test.slope");
    assertTrue(grade.isSelected());
    assertTerraceUnavailable(terrace);
    slope.getModel().setArmed(true);
    slope.getModel().setPressed(true);
    rail.setSize(width, rail.getPreferredSize().height);
    layout(rail);
    var select = toolButton(rail, "tools.select");
    for (var child : List.of(grade, terrace, slope)) {
      assertEquals(select.getWidth(), child.getWidth());
      assertEquals(select.getHeight(), child.getHeight());
      assertEquals(select.getX(), child.getX());
    }
    assertEquals(width, rail.getPreferredSize().width);
  }

  private static void assertRunWidgetAlignment(WorkspaceToolbar toolbar) {
    toolbar.solveStatus(
        new SolveStatus(
            "grade",
            SolveStanding.NEEDS_SOLVE,
            Optional.of("extension.test.grade"),
            Optional.empty(),
            Optional.empty()));
    toolbar.setSize(1440, StudioTheme.px("toolbar-height"));
    layout(toolbar);
    var site = button(toolbar, "workspaceSite");
    assertEquals(baseline(site, toolbar), baseline(button(toolbar, "workspaceSolve"), toolbar));
    for (var child : toolbar.getComponents()) {
      if (child instanceof JButton button && button.isVisible()) {
        assertEquals(centre(site, toolbar), centre(button, toolbar));
        if ("app.settings".equals(button.getClientProperty("studio.actionId"))) {
          var settings = Actions.get("app.settings");
          assertEquals(settings.name() + " (" + settings.keyText() + ")", button.getToolTipText());
        }
      }
    }
  }

  @Test
  void cancelSolveSharesAnActionWithEscapeOnlyWhileWaiting() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var invoked = new ArrayList<String>();
      var toolbar =
          new WorkspaceToolbar(
              "Depot", WorkspaceToolbar.Mode.LOCAL, new ToolbarActions(List.of(), invoked));
      var solve = button(toolbar, "workspaceSolve");
      var widget = (JComponent) solve.getParent();
      var keys = widget.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
      var escape = KeyStroke.getKeyStroke("ESCAPE");
      assertNull(keys.get(escape));

      toolbar.solveStatus(null, null, true, "grade");
      var waiting = named(toolbar, "workspaceSolveWait");
      assertTrue(waiting.isVisible());
      assertEquals("solve.cancel", solve.getClientProperty("studio.actionId"));
      assertEquals("solve.cancel", keys.get(escape));
      solve.doClick(0);
      var pressed =
          new KeyEvent(
              solve, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);
      assertTrue(
          SwingUtilities.notifyAction(
              widget.getActionMap().get(keys.get(escape)), escape, pressed, solve, 0));
      assertEquals(List.of("solve.cancel", "solve.cancel"), invoked);

      toolbar.solveStatus(null, null, false, "grade");
      assertFalse(waiting.isVisible());
      assertNull(keys.get(escape));
      assertEquals("Solve grade", solve.getText());
      assertEquals("solve.last-element", solve.getClientProperty("studio.actionId"));
      solve.doClick(0);
      assertEquals(List.of("solve.cancel", "solve.cancel", "solve.last-element"), invoked);
    });
  }

  @Test
  void toolRailMatchesTheControlSheetInAllThemes() throws Exception {
    for (var theme : Theme.values()) {
      var fixture = ExtensionUiFixture.edt(() -> createToolRail(theme));
      for (int width : new int[] {480, 700, 960, 700, 480}) {
        ExtensionUiFixture.edt(() -> {
          fixture.host().setSize(width, 360);
          layout(fixture.host());
          assertToolRail(fixture.rail());
          return null;
        });
        ReviewScreenshotTest.shoot(
            "tool-rail-" + width, theme, fixture.host(), new Dimension(width, 360));
        ExtensionUiFixture.edt(() -> {
          assertToolSelectionFollowsExtension(fixture);
          return null;
        });
      }
    }
  }

  private static ToolRailFixture createToolRail(Theme theme) {
    StudioTheme.install(theme);
    var toolbar = extensionToolbar(List.of());
    var gradeActive = new AtomicBoolean(true);
    toolbar.extensionGroups(List.of(drawingTools(gradeActive::get)));
    var rail = toolbar.previewTools();
    if (rail.getParent() != null) rail.getParent().remove(rail);
    var host = new JPanel(new BorderLayout());
    StudioTheme.bg(host, "surface-panel");
    var canvas = new JPanel();
    StudioTheme.bg(canvas, "surface-panel");
    host.add(canvas, BorderLayout.CENTER);
    host.add(rail, BorderLayout.LINE_START);
    return new ToolRailFixture(host, rail, toolbar, gradeActive);
  }

  private static WorkspaceToolbar extensionToolbar(List<String> commands) {
    return new WorkspaceToolbar(
        "Depot",
        WorkspaceToolbar.Mode.LOCAL,
        new ToolbarActions(commands, new ArrayList<>()) {
          @Override
          public String unavailableReason(String id) {
            return id.equals("extension.test.terrace") ? "Open a design file." : null;
          }
        });
  }

  private static WorkspaceToolbar.ExtensionGroup drawingTools(BooleanSupplier gradeActive) {
    return new WorkspaceToolbar.ExtensionGroup(
        "earthworks",
        "Earthworks",
        List.of(
            new WorkspaceToolbar.ExtensionCommand(
                "extension.test.grade", "Grade area", "Set a grade.", "area", "A", gradeActive),
            new WorkspaceToolbar.ExtensionCommand(
                "extension.test.terrace", "Terrace", "Make levels.", "area", "T", () -> false),
            new WorkspaceToolbar.ExtensionCommand(
                "extension.test.slope", "Trim slope", "Shape a slope.", "area", "S", () -> false)));
  }

  private static void assertToolRail(JComponent rail) {
    var select = toolButton(rail, "tools.select");
    var grade = toolButton(rail, "extension.test.grade");
    var terrace = toolButton(rail, "extension.test.terrace");
    var slope = toolButton(rail, "extension.test.slope");
    assertTrue(select.getParent().getY() < grade.getParent().getY());
    assertTrue(grade.getParent().getY() < terrace.getParent().getY());
    assertTrue(terrace.getParent().getY() < slope.getParent().getY());
    assertTrue(grade.isSelected());
    assertFalse(select.isSelected());
    assertTerraceUnavailable(terrace);
    if (grade.getText().isEmpty()) {
      assertEquals(StudioTheme.px("stripe-width"), rail.getWidth());
      assertEquals("", terrace.getText());
    } else {
      assertTrue(rail.getWidth() > StudioTheme.px("stripe-width"));
      assertEquals("Select", select.getText());
      assertEquals("Grade area", grade.getText());
      assertEquals("Terrace", terrace.getText());
      assertEquals("Trim slope", slope.getText());
      for (var tool : List.of(select, grade, terrace, slope))
        assertTrue(tool.getWidth() >= tool.getPreferredSize().width, tool.getText());
      for (var child : select.getParent().getComponents())
        if (child instanceof JLabel) assertFalse(child.isVisible());
    }
    assertTrue(select.getToolTipText().contains("Select (Esc)"));
  }

  private static void assertTerraceUnavailable(AbstractButton terrace) {
    assertTrue(terrace.isEnabled() && terrace.isFocusable());
    assertTrue(terrace.getToolTipText().contains("Terrace (T)"));
    assertTrue(terrace.getToolTipText().contains("Open a design file."));
  }

  private static void assertToolSelectionFollowsExtension(ToolRailFixture fixture) {
    var select = toolButton(fixture.rail(), "tools.select");
    var grade = toolButton(fixture.rail(), "extension.test.grade");
    fixture.gradeActive().set(false);
    fixture.toolbar().refreshExtensionAvailability();
    assertTrue(select.isSelected());
    assertFalse(grade.isSelected());
    fixture.gradeActive().set(true);
    fixture.toolbar().refreshExtensionAvailability();
    assertTrue(grade.isSelected());
    assertFalse(select.isSelected());
  }

  private static AbstractButton toolButton(JComponent rail, String id) {
    return (AbstractButton) named(rail, "extension-action-" + id);
  }

  private record ToolRailFixture(
      JPanel host, JComponent rail, WorkspaceToolbar toolbar, AtomicBoolean gradeActive) {}

  private static class ToolbarActions implements ActionContext {
    private final List<String> commands;
    private final List<String> invoked;

    ToolbarActions(List<String> commands, List<String> invoked) {
      this.commands = commands;
      this.invoked = invoked;
    }

    @Override
    public void run(String id) {
      invoked.add(id);
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}

    @Override
    public List<String> toolbarCommands() {
      return commands;
    }
  }

  /// Until the engine reports a snapshot, the chip shows that the snapshot is loading.
  @Test
  void theSnapshotChipSaysLoadingWhileTheEngineStarts() throws Exception {
    for (var theme : Theme.values()) {
      var bar =
          ExtensionUiFixture.edt(() -> {
            StudioTheme.install(theme);
            var toolbar =
                new WorkspaceToolbar(
                    "Depot",
                    WorkspaceToolbar.Mode.LOCAL,
                    new ActionContext() {
                      public void run(String id) {}

                      public String commandLine(String id) {
                        return null;
                      }

                      public void status(String text) {}

                      public String unavailableReason(String id) {
                        return null;
                      }
                    });
            toolbar.snapshot(null, null, true, true);
            toolbar.setSize(1440, StudioTheme.px("toolbar-height"));
            layout(toolbar);
            return toolbar;
          });
      ReviewScreenshotTest.shoot(
          "snapshot-loading", theme, bar, new Dimension(720, bar.getHeight()));
    }
  }

  @Test
  void savedSnapshotsDoNotBecomeActiveUntilTheEngineAcceptsOne() throws Exception {
    var date = CommandFlowTest.SNAPSHOT.modified();
    var prefix = "91a803b2ac7e";
    var saved = new StoredInputs.Stored(prefix + "f".repeat(52), "manifest", date);
    var other = new StoredInputs.Stored(prefix + "1".repeat(52), "manifest", date);
    var files = List.of(saved, other);
    var unavailable = "Start the engine to choose saved files.";
    for (var theme : Theme.values()) {
      var menu =
          ExtensionUiFixture.edt(() -> {
            StudioTheme.install(theme);
            var canSelect = new boolean[1];
            var toolbar =
                new WorkspaceToolbar(
                    "Depot",
                    WorkspaceToolbar.Mode.LOCAL,
                    new ActionContext() {
                      public void run(String id) {}

                      public String commandLine(String id) {
                        return null;
                      }

                      public void status(String text) {}

                      public String unavailableReason(String id) {
                        return !canSelect[0] && id.equals("engine.change-snapshot")
                            ? unavailable
                            : null;
                      }
                    });
            // While the engine starts with no snapshot known yet, the chip says it is
            // loading, not that nothing was chosen.
            toolbar.snapshot(null, null, true, true);
            var anchor = button(toolbar, "workspaceSnapshot");
            assertTrue(anchor.isVisible());
            assertEquals("World snapshot · Loading… ▾", anchor.getText());
            toolbar.snapshot(null, null, true, false);
            assertTrue(anchor.getText().startsWith("No world snapshot selected"));
            var popup = toolbar.snapshotMenu(files, null, file -> fail("Unavailable"));
            assertEquals(4, popup.getComponentCount());
            var first = (javax.swing.JRadioButtonMenuItem) popup.getComponent(0);
            var second = (javax.swing.JRadioButtonMenuItem) popup.getComponent(1);
            assertNotEquals(first.getText(), second.getText());
            assertFalse(first.isSelected());
            assertFalse(second.isSelected());
            assertFalse(second.isEnabled());
            var description = second.getAccessibleContext().getAccessibleDescription();
            assertTrue(description.contains(other.digest()));
            assertTrue(description.contains(unavailable));

            // Two fetches of one day read apart by their time.
            toolbar.snapshot(other.digest(), other, true, false);
            assertEquals(
                "World snapshot · file modified "
                    + org.assemblyengine.studio.ui.Dates.dayAndTime(date)
                    + " ▾",
                anchor.getText());
            assertTrue(anchor.getText().matches(".* \\d\\d:\\d\\d ▾"), anchor.getText());

            String missing = "c".repeat(64);
            toolbar.snapshot(missing, null, true, false);
            assertTrue(anchor.getToolTipText().contains(missing));
            var unresolved = toolbar.snapshotMenu(files, missing, ignored -> {});
            assertFalse(((AbstractButton) unresolved.getComponent(0)).isSelected());
            assertFalse(((AbstractButton) unresolved.getComponent(1)).isSelected());
            assertEquals(
                Actions.get("site.snapshot-details").name(),
                ((AbstractButton) unresolved.getComponent(4)).getText());
            var empty = toolbar.snapshotMenu(List.of(), null, ignored -> {});
            assertEquals(1, empty.getComponentCount());
            assertInstanceOf(javax.swing.JMenuItem.class, empty.getComponent(0));
            canSelect[0] = true;

            var accepted = toolbar.snapshotMenu(files, other.digest(), ignored -> {});
            assertFalse(((AbstractButton) accepted.getComponent(0)).isSelected());
            assertTrue(((AbstractButton) accepted.getComponent(1)).isSelected());
            return accepted;
          });
      ReviewScreenshotTest.shoot(
          "toolbar-snapshot-menu", theme, menu, ExtensionUiFixture.edt(menu::getPreferredSize));
    }
  }

  private static int centre(JComponent component, WorkspaceToolbar toolbar) {
    return SwingUtilities.convertPoint(component, 0, component.getHeight() / 2, toolbar).y;
  }

  private static int baseline(JComponent component, WorkspaceToolbar toolbar) {
    return SwingUtilities.convertPoint(
            component,
            0,
            component.getBaseline(component.getWidth(), component.getHeight()),
            toolbar)
        .y;
  }

  private static JButton button(Container root, String name) {
    return (JButton) named(root, name);
  }

  private static JComponent named(Container root, String name) {
    if (root instanceof JComponent component && name.equals(component.getName())) return component;
    for (Component child : root.getComponents()) {
      if (child instanceof JComponent component && name.equals(component.getName()))
        return component;
      if (child instanceof Container container) {
        try {
          return named(container, name);
        } catch (IllegalArgumentException ignored) {
        }
      }
    }
    throw new IllegalArgumentException("Missing component " + name);
  }

  private static void layout(Container container) {
    container.doLayout();
    for (Component child : container.getComponents()) {
      if (child instanceof Container nested) layout(nested);
    }
  }
}
