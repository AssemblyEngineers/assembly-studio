package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AllFindingsTest {
  /// After an Apply and a fetch, Create plan gives a warning on each element whose cells are
  /// already in place. That is a result, which the plan pane says, and listed as findings it read
  /// as six problems to the builder and to the agent, which is sent this list. A wrongly made
  /// element that sets no cell is still a finding.
  @org.junit.jupiter.api.Test
  void cellsAlreadyInPlaceAreNotListedAsFindings() throws Exception {
    var finished = finished(false);
    var saved = shown(finished).stream().filter(f -> "AE5007".equals(f.code())).toList();
    assertEquals(1, saved.size(), saved.toString());
    assertEquals("sets_no_cells", saved.getFirst().cause());
    assertEquals("1 finding. 1 element is already in the world.", finished.counted());
    assertEquals(1, finished.problems().size());
  }

  /// A plan that also releases an element, as a rename does, keeps the warning: the new name owns
  /// none of the cells in place, and the result says so in plain words. So does a plan whose
  /// manifest was not read.
  @org.junit.jupiter.api.Test
  void cellsInPlaceStayFindingsWhenThePlanReleasesAnElement() throws Exception {
    var renamed = finished(true);
    var saved = shown(renamed).stream().filter(f -> "AE5007".equals(f.code())).toList();
    assertEquals(2, saved.size(), saved.toString());
    assertTrue(renamed.counted().startsWith("2 findings. "), renamed.counted());
    assertTrue(renamed.counted().endsWith(org.assemblyengine.studio.cli.PlanEvents.RENAMED));
    var unread = finished(null);
    assertEquals(2, shown(unread).stream().filter(f -> "AE5007".equals(f.code())).count());
    assertEquals("2 findings.", unread.counted());
  }

  private static org.assemblyengine.studio.cli.PlanEvents.Finished finished(Boolean releases) {
    return new org.assemblyengine.studio.cli.PlanEvents.Finished(
        "p-6ffcaa84719fc98c",
        ".ae/plans/p-6ffcaa84719fc98c",
        java.util.List.of(
            new org.assemblyengine.studio.contracts.EngineFinding(
                "AE5007",
                "nothing_written",
                "platform wrote nothing: nothing_written.",
                null,
                null,
                null,
                "platform"),
            new org.assemblyengine.studio.contracts.EngineFinding(
                "AE5007",
                "sets_no_cells",
                "marker wrote nothing: sets_no_cells.",
                null,
                null,
                null,
                "marker")),
        releases);
  }

  private static java.util.List<org.assemblyengine.studio.findings.Findings.Finding> shown(
      org.assemblyengine.studio.cli.PlanEvents.Finished finished) throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
    var runs = new LocalCommandRuns();
    var entry =
        runs.submit(
            "planGeneration",
            org.assemblyengine.studio.cli.PlanGeneration.invocation(
                Path.of("/ae"), site.root(), "a".repeat(64), "b".repeat(64), ""),
            new LocalCommandPanel.Run() {
              public org.assemblyengine.studio.cli.CommandReport run(
                  org.assemblyengine.studio.cli.Invocation invocation) {
                return new org.assemblyengine.studio.cli.CommandReport(
                    "Plan created",
                    "",
                    "",
                    org.assemblyengine.studio.cli.ProcessRunner.Lifecycle.notLaunched(),
                    new org.assemblyengine.studio.cli.CommandReport.Plan(finished));
              }

              public void cancel() {}
            },
            10000);
    var done = new java.util.concurrent.CountDownLatch(1);
    entry.subscribe(() -> {
      if (!entry.running()) done.countDown();
    });
    if (entry.running()) assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS));
    var shown = new java.util.ArrayList<org.assemblyengine.studio.findings.Findings.Finding>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var all = new AllFindings(site, runs, f -> {}, run -> {});
      all.onShown(list -> {
        shown.clear();
        shown.addAll(list);
      });
    });
    return shown;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void liveCardsOpenOnNavigationAndSavedResultsStayInThePopover(Theme theme) throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
    var view = new WorkspaceView[1];
    var runs = new LocalCommandRuns();
    var recording = new java.util.concurrent.atomic.AtomicReference<LocalCommandRuns.Entry>();
    var invocation =
        org.assemblyengine.studio.cli.RenderGeneration.invocation(
            Path.of("/ae"), site.root(), "p-5160af9d302b9546", "assets.zip", "iso", "change");
    var earlier =
        runs.submit(
            "renderGeneration",
            invocation,
            new LocalCommandPanel.Run() {
              public org.assemblyengine.studio.cli.CommandReport run(
                  org.assemblyengine.studio.cli.Invocation invocation) {
                return new org.assemblyengine.studio.cli.CommandReport(
                    "Render unavailable",
                    "",
                    "",
                    org.assemblyengine.studio.cli.ProcessRunner.Lifecycle.notLaunched(),
                    new org.assemblyengine.studio.cli.CommandReport.Render(
                        java.util.List.of(
                            new org.assemblyengine.studio.contracts.EngineFinding(
                                "AE7001",
                                "no_cells",
                                "The plan has no cells to render.",
                                null,
                                null,
                                null,
                                null))));
              }

              public void cancel() {}
            },
            10000);
    var done = new java.util.concurrent.CountDownLatch(1);
    earlier.subscribe(() -> {
      if (!earlier.running()) done.countDown();
    });
    if (earlier.running()) assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      view[0] = new WorkspaceView(site);
    });
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      SwingUtilities.invokeAndWait(() ->
          assertDoesNotThrow(() -> {
            var workspace = view[0];
            workspace.setSize(1440, 900);
            layout(workspace);
            assertFalse(site.lsp().diagnostics().isEmpty());
            assertNull(find(workspace, FindingCard.class), "Findings arrive without a card");
            workspace.run("go.next-finding");
            layout(workspace);
            var card = find(workspace, FindingCard.class);
            assertNotNull(card);
            assertTrue(card.getWidth() > 0);
            assertTrue(card.isFocusable());
            screenshot(workspace, "inline-finding-" + theme.id());
            var parent = (org.fife.ui.rsyntaxtextarea.RSyntaxTextArea) card.getParent();
            workspace.setSize(580, 880);
            layout(workspace);
            assertFalse(parent.getLineWrap(), "Narrow source stays unwrapped by default");
            var menus = org.assemblyengine.studio.actions.MenuBars.build(workspace);
            var viewMenu =
                java.util.stream.IntStream.range(0, menus.getMenuCount())
                    .mapToObj(menus::getMenu)
                    .filter(menu -> "View".equals(menu.getText()))
                    .findFirst()
                    .orElseThrow();
            var toggle = find(viewMenu.getPopupMenu(), JCheckBoxMenuItem.class, "Soft wrap");
            assertNotNull(toggle);
            assertFalse(toggle.isSelected());
            toggle.doClick();
            layout(workspace);
            screenshot(workspace, "inline-finding-wrapped-" + theme.id());
            assertTrue(parent.getLineWrap());
            toggle.doClick();
            assertFalse(parent.getLineWrap());
            toggle.doClick();
            layout(workspace);
            assertTrue(parent.getWrapStyleWord());
            assertNotNull(card.getInputMap().get(KeyStroke.getKeyStroke("TAB")));
            assertTrue(find(card, JButton.class, "Go to source").isFocusable());
            var shortcut =
                org.assemblyengine.studio.actions.Actions.get("go.next-finding").keyStroke();
            var next = card.getInputMap().get(shortcut);
            assertEquals("go.next-finding", next);
            card.getActionMap().get(next).actionPerformed(null);
            assertNotSame(card, find(workspace, FindingCard.class));
            var all = new AllFindings(site, runs, f -> {}, recording::set);
            var surface = all.surface();
            @SuppressWarnings("unchecked")
            JList<AllFindings.Row> list = (JList<AllFindings.Row>) find(surface, JList.class);
            var filter = find(surface, JComboBox.class);
            assertNotNull(list);
            assertTrue(list.getModel().getSize() > site.lsp().diagnostics().size());
            filter.setSelectedItem("Live");
            assertEquals(site.lsp().diagnostics().size(), list.getModel().getSize());
            filter.setSelectedItem("Live and saved");
            all.showEarlier(earlier, workspace);
            var row = list.getSelectedValue();
            assertSame(earlier, row.run());
            assertEquals("Earlier render", row.source());
            surface.setSize(surface.getPreferredSize());
            layout(surface);
            var liveRow =
                java.util.stream.IntStream.range(0, list.getModel().getSize())
                    .mapToObj(i -> list.getModel().getElementAt(i))
                    .filter(AllFindings.Row::live)
                    .findFirst()
                    .orElseThrow();
            var rendered =
                list.getCellRenderer().getListCellRendererComponent(list, liveRow, 0, false, false);
            var location =
                java.util.Arrays.stream(((Container) rendered).getComponents())
                    .filter(JLabel.class::isInstance)
                    .map(JLabel.class::cast)
                    .filter(label -> label.getFont().equals(StudioTheme.font("code-small")))
                    .findFirst()
                    .orElse(null);
            assertNotNull(location);
            assertEquals(liveRow.place(), location.getText());
            assertTrue(location.isVisible());
            assertEquals(
                FindingCopy.title(liveRow.finding()) + " · " + liveRow.place(),
                ((JComponent) rendered).getToolTipText());
            assertEquals(
                FindingCopy.headline(liveRow.finding()) + ", " + liveRow.place(),
                rendered.getAccessibleContext().getAccessibleName());
            screenshot(surface, "all-findings-" + theme.id());
            var copy = find(surface, JButton.class, "Copy");
            assertNotNull(copy);
            assertTrue(copy.isFocusable());
            var expanded = copy.getParent().getParent();
            assertTrue(expanded.isVisible());
            var details = find(surface, javax.swing.JToggleButton.class, "Details");
            assertNotNull(details);
            assertTrue(details.isSelected());
            details.doClick();
            assertFalse(expanded.isVisible());
            details.doClick();
            assertTrue(expanded.isVisible());
            var diagnostic = find(expanded, javax.swing.JTextArea.class);
            assertTrue(diagnostic.getText().contains("AE7001"));
            assertTrue(diagnostic.getText().contains("no_cells"));
            copy.doClick();
            assertEquals(diagnostic.getText(), diagnostic.getSelectedText());
            surface.setSize(surface.getPreferredSize());
            layout(surface);
            screenshot(surface, "all-findings-details-" + theme.id());
            var button = find(surface, JButton.class, "Open run");
            assertNotNull(button);
            button.doClick();
            assertSame(earlier, recording.get());
            var count = FindingCount.item(site.lsp(), null);
            assertEquals("2 errors", count.getText());
            workspace.run("finding.close");
            assertNull(find(workspace, FindingCard.class));
            workspace.run("go.prev-finding");
            assertNotNull(find(workspace, FindingCard.class));
          }));
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  @org.junit.jupiter.api.Test
  void findingsCountToggleClosesOnlyAnOpenPopover() {
    var dismissed = new java.util.concurrent.atomic.AtomicBoolean();
    assertTrue(AllFindings.dismissIfOpen(true, () -> dismissed.set(true)));
    assertTrue(dismissed.get());
    dismissed.set(false);
    assertFalse(AllFindings.dismissIfOpen(false, () -> dismissed.set(true)));
    assertFalse(dismissed.get());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aReopenedFindingsPopupUsesTheCurrentTheme(Theme theme) throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      var other = theme == Theme.DARK ? Theme.LIGHT : Theme.DARK;
      StudioTheme.install(other);
      var findings = new AllFindings(site, new LocalCommandRuns(), f -> {}, r -> {});
      var surface = findings.surface();
      StudioTheme.switchTo(theme);
      surface.addNotify();
      try {
        assertEquals(
            StudioTheme.color("surface-raised"), find(surface, JList.class).getBackground());
        assertEquals(
            StudioTheme.color("surface-editor"), find(surface, JComboBox.class).getBackground());
        var heading = findHeading(surface);
        assertNotNull(heading);
        assertEquals(StudioTheme.color("text-primary"), heading.getForeground());
        surface.setSize(surface.getPreferredSize());
        layout(surface);
        assertDoesNotThrow(() -> screenshot(surface, "r13-findings-switched-" + theme.id()));
      } finally {
        surface.removeNotify();
      }

      StudioTheme.switchTo(other);
      findings.refresh();
      StudioTheme.switchTo(theme);
      surface.addNotify();
      try {
        assertEquals(
            StudioTheme.color("text-primary"), find(surface, JTextArea.class).getForeground());
      } finally {
        surface.removeNotify();
      }
    });
  }

  private static JLabel findHeading(Component component) {
    if (component instanceof JLabel label && "Findings".equals(label.getText())) return label;
    if (component instanceof Container parent)
      for (var child : parent.getComponents()) {
        var heading = findHeading(child);
        if (heading != null) return heading;
      }
    return null;
  }

  private static <T extends AbstractButton> T find(Component c, Class<T> type, String text) {
    if (type.isInstance(c) && text.equals(type.cast(c).getText())) return type.cast(c);
    if (c instanceof Container parent)
      for (var child : parent.getComponents()) {
        var match = find(child, type, text);
        if (match != null) return match;
      }
    return null;
  }

  private static <T> T find(Component c, Class<T> type) {
    if (type.isInstance(c)) return type.cast(c);
    if (c instanceof Container parent)
      for (var child : parent.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var c : parent.getComponents()) if (c instanceof Container child) layout(child);
  }

  private static void screenshot(JComponent c, String name) throws Exception {
    var image = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    try {
      c.printAll(g);
    } finally {
      g.dispose();
    }
    var directory = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(directory);
    assertTrue(ImageIO.write(image, "png", directory.resolve(name + ".png").toFile()));
  }
}
