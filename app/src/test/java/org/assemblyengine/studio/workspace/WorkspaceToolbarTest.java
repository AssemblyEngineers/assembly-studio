package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class WorkspaceToolbarTest {
  @Test
  void toolbarStatesFitAndKeepWorkingControlsInAllThemes() throws Exception {
    var out = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(out);
    var states =
        java.util.List.of(
            java.util.List.of(CommandFlow.FETCH),
            java.util.List.<String>of(),
            java.util.List.of(CommandFlow.PLAN),
            java.util.List.of(CommandFlow.RENDER, CommandFlow.APPLY),
            java.util.List.of(CommandFlow.RENDER),
            java.util.List.<String>of());
    for (var theme : Theme.values())
      for (int width : new int[] {960, 1440})
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          var table = new javax.swing.JPanel(new java.awt.GridLayout(states.size(), 1));
          for (var ids : states) {
            var invoked = new java.util.ArrayList<String>();
            ActionContext actions =
                new ActionContext() {
                  public void run(String id) {
                    invoked.add(id);
                  }

                  public String commandLine(String id) {
                    return null;
                  }

                  public void status(String text) {}

                  public java.util.List<String> toolbarCommands() {
                    return ids;
                  }
                };
            var siteName = "A long site name with wide letters " + "界".repeat(40);
            var bar = new WorkspaceToolbar(siteName, WorkspaceToolbar.Mode.LOCAL, actions);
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
            var visible = new java.util.ArrayList<String>();
            for (var child : bar.getComponents())
              if (child instanceof JButton b && b.isVisible()) {
                assertTrue(b.isEnabled() && b.isFocusable());
                assertTrue(
                    b.getWidth() >= b.getPreferredSize().width && b.getX() + b.getWidth() <= width);
                b.doClick(0);
                visible.add((String) b.getClientProperty("studio.actionId"));
              }
            var expected = new java.util.ArrayList<>(java.util.List.of("file.choose-recent-site"));
            if (!ids.contains(CommandFlow.FETCH)) expected.add("site.snapshots");
            expected.addAll(ids);
            expected.addAll(java.util.List.of("app.palette", "app.settings"));
            assertEquals(expected, visible);
            assertEquals(expected, invoked);
            var current = Path.of("/sites/active");
            var other = Path.of("/sites/other");
            var opened = new java.util.ArrayList<Path>();
            var menu = bar.siteMenu(java.util.List.of(current, other), current, opened::add);
            ((javax.swing.JMenuItem) menu.getComponent(1)).doClick(0);
            assertEquals(java.util.List.of(other), opened);
            assertEquals("Open site…", ((javax.swing.JMenuItem) menu.getComponent(3)).getText());
            assertEquals(
                "New site from a server…",
                ((javax.swing.JMenuItem) menu.getComponent(4)).getText());
            var selected = new java.util.ArrayList<StoredInputs.Stored>();
            var snapshots = bar.snapshotMenu(List.of(saved), saved.digest(), selected::add);
            var row = (javax.swing.JRadioButtonMenuItem) snapshots.getComponent(0);
            assertTrue(row.isSelected());
            assertEquals(saved.digest(), row.getToolTipText());
            row.doClick(0);
            assertEquals(java.util.List.of(saved), selected);
            assertEquals(
                "Fetch world…", ((javax.swing.JMenuItem) snapshots.getComponent(2)).getText());
            assertEquals(
                "World snapshot details",
                ((javax.swing.JMenuItem) snapshots.getComponent(3)).getText());
          }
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

  @Test
  void viewportToolsKeepTheirColumnAndTheRunWidgetKeepsTheTitleBaseline() throws Exception {
    for (var theme : Theme.values()) {
      var bar =
          ExtensionUiFixture.edt(() -> {
            StudioTheme.install(theme);
            var actions =
                new ActionContext() {
                  public void run(String id) {}

                  public String commandLine(String id) {
                    return null;
                  }

                  public void status(String text) {}

                  public List<String> toolbarCommands() {
                    return List.of(CommandFlow.PLAN);
                  }

                  public String unavailableReason(String id) {
                    return id.equals("extension.test.terrace") ? "Open a design file." : null;
                  }
                };
            var toolbar = new WorkspaceToolbar("Depot", WorkspaceToolbar.Mode.LOCAL, actions);
            var saved = CommandFlowTest.SNAPSHOT;
            toolbar.snapshot(saved.digest(), saved, true, false);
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
            toolbar.extensionGroups(
                List.of(
                    new WorkspaceToolbar.ExtensionGroup(
                        "earthworks",
                        "Earthworks",
                        List.of(
                            new WorkspaceToolbar.ExtensionCommand(
                                "extension.test.grade",
                                "Grade area",
                                "Set a grade.",
                                "area",
                                "A",
                                () -> true),
                            new WorkspaceToolbar.ExtensionCommand(
                                "extension.test.terrace",
                                "Terrace",
                                "Make levels.",
                                "area",
                                "T",
                                () -> false),
                            new WorkspaceToolbar.ExtensionCommand(
                                "extension.test.slope",
                                "Trim slope",
                                "Shape a slope.",
                                "area",
                                "S",
                                () -> false)))));
            assertTrue(toolbar.hasDrawingTools());
            assertEquals(2, toolChanges[0]);
            var strip = toolbar.previewTools();
            int width = strip.getPreferredSize().width;
            var selected = (AbstractButton) named(strip, "extension-action-extension.test.grade");
            var disabled = (AbstractButton) named(strip, "extension-action-extension.test.terrace");
            var pressed = (AbstractButton) named(strip, "extension-action-extension.test.slope");
            assertTrue(selected.isSelected());
            assertTrue(disabled.isEnabled() && disabled.isFocusable());
            assertTrue(disabled.getToolTipText().contains("Terrace (T)"));
            assertTrue(disabled.getToolTipText().contains("Open a design file."));
            pressed.getModel().setArmed(true);
            pressed.getModel().setPressed(true);
            strip.setSize(width, strip.getPreferredSize().height);
            layout(strip);
            var select = (AbstractButton) named(strip, "extension-action-tools.select");
            for (var child : new AbstractButton[] {selected, disabled, pressed}) {
              assertEquals(select.getWidth(), child.getWidth());
              assertEquals(select.getHeight(), child.getHeight());
              assertEquals(select.getX(), child.getX());
            }
            assertEquals(width, strip.getPreferredSize().width);
            var empty = java.util.Optional.<String>empty();
            toolbar.solveStatus(
                new org.assemblyengine.studio.api.Contributions.SolveStatus(
                    "grade",
                    org.assemblyengine.studio.api.Contributions.SolveStanding.NEEDS_SOLVE,
                    java.util.Optional.of("extension.test.grade"),
                    empty,
                    empty));
            toolbar.setSize(1440, StudioTheme.px("toolbar-height"));
            layout(toolbar);
            var site = button(toolbar, "workspaceSite");
            assertEquals(
                baseline(site, toolbar), baseline(button(toolbar, "workspaceSolve"), toolbar));
            for (var child : toolbar.getComponents()) {
              if (child instanceof JButton button && button.isVisible()) {
                assertEquals(centre(site, toolbar), centre(button, toolbar));
                if ("app.settings".equals(button.getClientProperty("studio.actionId"))) {
                  var settings = Actions.get("app.settings");
                  assertEquals(
                      settings.name() + " (" + settings.keyText() + ")", button.getToolTipText());
                }
              }
            }
            return toolbar;
          });
      ReviewScreenshotTest.shoot(
          "toolbar-extension-states", theme, bar, new Dimension(1440, bar.getHeight()));
    }
  }

  @Test
  void toolRailMatchesTheControlSheetInAllThemes() throws Exception {
    for (var theme : Theme.values()) {
      var parts =
          ExtensionUiFixture.edt(() -> {
            StudioTheme.install(theme);
            var actions =
                new ActionContext() {
                  public void run(String id) {}

                  public String commandLine(String id) {
                    return null;
                  }

                  public void status(String text) {}

                  public List<String> toolbarCommands() {
                    return List.of();
                  }

                  public String unavailableReason(String id) {
                    return id.equals("extension.test.terrace") ? "Open a design file." : null;
                  }
                };
            var toolbar = new WorkspaceToolbar("Depot", WorkspaceToolbar.Mode.LOCAL, actions);
            var gradeActive = new AtomicBoolean(true);
            toolbar.extensionGroups(
                List.of(
                    new WorkspaceToolbar.ExtensionGroup(
                        "earthworks",
                        "Earthworks",
                        List.of(
                            new WorkspaceToolbar.ExtensionCommand(
                                "extension.test.grade",
                                "Grade area",
                                "Set a grade.",
                                "area",
                                "A",
                                gradeActive::get),
                            new WorkspaceToolbar.ExtensionCommand(
                                "extension.test.terrace",
                                "Terrace",
                                "Make levels.",
                                "area",
                                "T",
                                () -> false),
                            new WorkspaceToolbar.ExtensionCommand(
                                "extension.test.slope",
                                "Trim slope",
                                "Shape a slope.",
                                "area",
                                "S",
                                () -> false)))));
            var rail = toolbar.previewTools();
            if (rail.getParent() != null) rail.getParent().remove(rail);
            var host = new javax.swing.JPanel(new java.awt.BorderLayout());
            StudioTheme.bg(host, "surface-panel");
            var canvas = new javax.swing.JPanel();
            StudioTheme.bg(canvas, "surface-panel");
            host.add(canvas, java.awt.BorderLayout.CENTER);
            host.add(rail, java.awt.BorderLayout.LINE_START);
            return new Object[] {host, rail, toolbar, gradeActive};
          });
      var host = (javax.swing.JPanel) parts[0];
      var rail = (JComponent) parts[1];
      var toolbar = (WorkspaceToolbar) parts[2];
      var gradeActive = (AtomicBoolean) parts[3];
      for (int width : new int[] {480, 700, 960, 700, 480}) {
        ExtensionUiFixture.edt(() -> {
          host.setSize(width, 360);
          layout(host);
          var select = (AbstractButton) named(rail, "extension-action-tools.select");
          var grade = (AbstractButton) named(rail, "extension-action-extension.test.grade");
          var terrace = (AbstractButton) named(rail, "extension-action-extension.test.terrace");
          var slope = (AbstractButton) named(rail, "extension-action-extension.test.slope");
          assertTrue(select.getParent().getY() < grade.getParent().getY());
          assertTrue(grade.getParent().getY() < terrace.getParent().getY());
          assertTrue(terrace.getParent().getY() < slope.getParent().getY());
          assertTrue(grade.isSelected());
          assertFalse(select.isSelected());
          assertTrue(terrace.isEnabled() && terrace.isFocusable());
          assertTrue(terrace.getToolTipText().contains("Terrace (T)"));
          assertTrue(terrace.getToolTipText().contains("Open a design file."));
          if (grade.getText().isEmpty()) {
            assertEquals(StudioTheme.px("stripe-width"), rail.getWidth());
            assertEquals("", terrace.getText());
          } else {
            assertTrue(rail.getWidth() > StudioTheme.px("stripe-width"));
            assertEquals("Select", select.getText());
            assertEquals("Grade area", grade.getText());
            assertEquals("Terrace", terrace.getText());
            assertEquals("Trim slope", slope.getText());
            for (var tool : new AbstractButton[] {select, grade, terrace, slope})
              assertTrue(tool.getWidth() >= tool.getPreferredSize().width, tool.getText());
            for (var child : select.getParent().getComponents())
              if (child instanceof javax.swing.JLabel) assertFalse(child.isVisible());
          }
          assertTrue(select.getToolTipText().contains("Select (Esc)"));
          return null;
        });
        ReviewScreenshotTest.shoot("tool-rail-" + width, theme, host, new Dimension(width, 360));
        ExtensionUiFixture.edt(() -> {
          var select = (AbstractButton) named(rail, "extension-action-tools.select");
          var grade = (AbstractButton) named(rail, "extension-action-extension.test.grade");
          gradeActive.set(false);
          toolbar.refreshExtensionAvailability();
          assertTrue(select.isSelected());
          assertFalse(grade.isSelected());
          gradeActive.set(true);
          toolbar.refreshExtensionAvailability();
          assertTrue(grade.isSelected());
          assertFalse(select.isSelected());
          return null;
        });
      }
    }
  }

  /// C-1: while the engine starts, the chip says the snapshot is loading.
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
          "r10-snapshot-loading", theme, bar, new Dimension(720, bar.getHeight()));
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
            // C-1: while the engine starts with no snapshot known yet, the chip says it is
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
