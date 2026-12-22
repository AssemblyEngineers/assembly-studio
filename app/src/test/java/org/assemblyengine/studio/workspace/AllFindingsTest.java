package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitCompletion;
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
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.findings.AllFindings;
import org.assemblyengine.studio.workspace.findings.FindingCount;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AllFindingsTest {
  /// After an Apply and a fetch, Create plan gives a warning on each element whose cells are
  /// already in place. That is a result, which the plan pane says, and listed as findings it read
  /// as six problems to the builder and to the agent, which is sent this list. A wrongly made
  /// element that sets no cell is still a finding.
  @Test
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
  @Test
  void cellsInPlaceStayFindingsWhenThePlanReleasesAnElement() throws Exception {
    var renamed = finished(true);
    var saved = shown(renamed).stream().filter(f -> "AE5007".equals(f.code())).toList();
    assertEquals(2, saved.size(), saved.toString());
    assertTrue(renamed.counted().startsWith("2 findings. "), renamed.counted());
    assertTrue(renamed.counted().endsWith(PlanEvents.RENAMED));
    var unread = finished(null);
    assertEquals(2, shown(unread).stream().filter(f -> "AE5007".equals(f.code())).count());
    assertEquals("2 findings.", unread.counted());
  }

  private static DemoSite demoSite() {
    return DemoSite.open(
        Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
  }

  private static PlanEvents.Finished finished(Boolean releases) {
    return new PlanEvents.Finished(
        "p-6ffcaa84719fc98c",
        ".ae/plans/p-6ffcaa84719fc98c",
        List.of(
            new EngineFinding(
                "AE5007",
                "nothing_written",
                "platform wrote nothing: nothing_written.",
                null,
                null,
                null,
                "platform"),
            new EngineFinding(
                "AE5007",
                "sets_no_cells",
                "marker wrote nothing: sets_no_cells.",
                null,
                null,
                null,
                "marker")),
        releases);
  }

  private static List<Finding> shown(PlanEvents.Finished finished) throws Exception {
    var site = demoSite();
    var runs = new LocalCommandRuns();
    var entry =
        reportRun(
            runs,
            "planGeneration",
            PlanGeneration.invocation(
                Path.of("/ae"), site.root(), "a".repeat(64), "b".repeat(64), ""),
            new CommandReport(
                "Plan created",
                "",
                "",
                ProcessRunner.Lifecycle.notLaunched(),
                new CommandReport.Plan(finished)));
    awaitCompletion(entry);
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var all = new AllFindings(site, runs, f -> {}, run -> {});
      var shown = new AtomicReference<List<Finding>>();
      try {
        all.onShown(list -> shown.set(List.copyOf(list)));
        return shown.get();
      } finally {
        all.close();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void liveCardsOpenOnNavigationAndSavedResultsStayInThePopover(Theme theme) throws Exception {
    var site = demoSite();
    var runs = new LocalCommandRuns();
    var earlier = earlierRender(site, runs);
    awaitCompletion(earlier);
    var workspace =
        onEdt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(site);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(workspace);
      onEdt(() -> {
        assertFalse(site.lsp().diagnostics().isEmpty());
        verifyLiveCardNavigation(workspace, theme);
        verifySavedRenderPopover(site, workspace, runs, earlier, theme);
        assertEquals("2 errors", FindingCount.item(site.lsp(), null).getText());
        workspace.run("finding.close");
        assertNull(find(workspace, FindingsTestHooks.CARD));
        workspace.run("go.prev-finding");
        assertNotNull(find(workspace, FindingsTestHooks.CARD));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(workspace::dispose);
    }
  }

  private static LocalCommandRuns.Entry earlierRender(DemoSite site, LocalCommandRuns runs) {
    var finding =
        new EngineFinding(
            "AE7001", "no_cells", "The plan has no cells to render.", null, null, null, null);
    var invocation =
        RenderGeneration.invocation(
            Path.of("/ae"), site.root(), "p-5160af9d302b9546", "assets.zip", "iso", "change");
    return reportRun(
        runs,
        "renderGeneration",
        invocation,
        new CommandReport(
            "Render unavailable",
            "",
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            new CommandReport.Render(List.of(finding))));
  }

  private static LocalCommandRuns.Entry reportRun(
      LocalCommandRuns runs, String operation, Invocation invocation, CommandReport report) {
    return runs.submit(
        operation,
        invocation,
        new LocalCommandPanel.Run() {
          public CommandReport run(Invocation ignored) {
            return report;
          }

          public void cancel() {}
        },
        10000);
  }

  private static void verifyLiveCardNavigation(WorkspaceView workspace, Theme theme)
      throws Exception {
    workspace.setSize(1440, 900);
    layout(workspace);
    assertNull(find(workspace, FindingsTestHooks.CARD), "Findings arrive without a card");
    workspace.run("go.next-finding");
    layout(workspace);
    var card = find(workspace, FindingsTestHooks.CARD);
    assertNotNull(card);
    assertTrue(card.getWidth() > 0);
    assertTrue(card.isFocusable());
    screenshot(workspace, "inline-finding-" + theme.id());
    var parent = (RSyntaxTextArea) card.getParent();
    workspace.setSize(580, 880);
    layout(workspace);
    assertFalse(parent.getLineWrap(), "Narrow source stays unwrapped by default");
    var menus = MenuBars.build(workspace);
    var viewMenu =
        IntStream.range(0, menus.getMenuCount())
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
    var shortcut = Actions.get("go.next-finding").keyStroke();
    var next = card.getInputMap().get(shortcut);
    assertEquals("go.next-finding", next);
    card.getActionMap().get(next).actionPerformed(null);
    assertNotSame(card, find(workspace, FindingsTestHooks.CARD));
  }

  private static void verifySavedRenderPopover(
      DemoSite site,
      WorkspaceView workspace,
      LocalCommandRuns runs,
      LocalCommandRuns.Entry earlier,
      Theme theme)
      throws Exception {
    var recording = new AtomicReference<LocalCommandRuns.Entry>();
    var all = new AllFindings(site, runs, f -> {}, recording::set);
    try {
      var surface = FindingsTestHooks.surface(all);
      JList<?> list = find(surface, JList.class);
      assertNotNull(list);
      var filter = find(surface, JComboBox.class);
      assertNotNull(filter);
      assertTrue(list.getModel().getSize() > site.lsp().diagnostics().size());
      filter.setSelectedItem("Recorded design");
      assertEquals(site.lsp().diagnostics().size(), list.getModel().getSize());
      filter.setSelectedItem("Recorded");
      all.showEarlier(earlier, workspace);
      assertTrue(FindingsTestHooks.isRow(list.getSelectedValue()));
      var row = FindingsTestHooks.row(list.getSelectedValue());
      assertSame(earlier, row.run());
      assertEquals("Earlier render", row.source());
      surface.setSize(surface.getPreferredSize());
      layout(surface);
      verifyLiveRowDescription(list);
      screenshot(surface, "all-findings-" + theme.id());
      verifyRenderDetails(surface, theme);
      var button = find(surface, JButton.class, "Open run");
      assertNotNull(button);
      button.doClick();
      assertSame(earlier, recording.get());
    } finally {
      all.close();
    }
  }

  private static <T> void verifyLiveRowDescription(JList<T> list) {
    var liveRow =
        IntStream.range(0, list.getModel().getSize())
            .mapToObj(i -> list.getModel().getElementAt(i))
            .filter(row -> FindingsTestHooks.isRow(row) && FindingsTestHooks.row(row).live())
            .findFirst()
            .orElseThrow();
    var row = FindingsTestHooks.row(liveRow);
    var rendered =
        list.getCellRenderer().getListCellRendererComponent(list, liveRow, 0, false, false);
    var location =
        Arrays.stream(((Container) rendered).getComponents())
            .filter(JLabel.class::isInstance)
            .map(JLabel.class::cast)
            .filter(label -> label.getFont().equals(StudioTheme.font("code-small")))
            .findFirst()
            .orElse(null);
    assertNotNull(location);
    assertEquals(row.place(), location.getText());
    assertTrue(location.isVisible());
    assertEquals(
        FindingCopy.title(row.finding()) + " · " + row.place(),
        ((JComponent) rendered).getToolTipText());
    assertEquals(
        FindingCopy.headline(row.finding()) + ", " + row.place(),
        rendered.getAccessibleContext().getAccessibleName());
  }

  private static void verifyRenderDetails(JComponent surface, Theme theme) throws Exception {
    var copy = find(surface, JButton.class, "Copy");
    assertNotNull(copy);
    assertTrue(copy.isFocusable());
    var expanded = copy.getParent().getParent();
    assertTrue(expanded.isVisible());
    var details = find(surface, JToggleButton.class, "Details");
    assertNotNull(details);
    assertTrue(details.isSelected());
    details.doClick();
    assertFalse(expanded.isVisible());
    details.doClick();
    assertTrue(expanded.isVisible());
    var diagnostic = find(expanded, JTextArea.class);
    assertTrue(diagnostic.getText().contains("AE7001"));
    assertTrue(diagnostic.getText().contains("no_cells"));
    copy.doClick();
    assertEquals(diagnostic.getText(), diagnostic.getSelectedText());
    surface.setSize(surface.getPreferredSize());
    layout(surface);
    screenshot(surface, "all-findings-details-" + theme.id());
  }

  @Test
  void findingsCountToggleClosesOnlyAnOpenPopover() {
    var dismissed = new AtomicBoolean();
    assertTrue(FindingsTestHooks.dismissIfOpen(true, () -> dismissed.set(true)));
    assertTrue(dismissed.get());
    dismissed.set(false);
    assertFalse(FindingsTestHooks.dismissIfOpen(false, () -> dismissed.set(true)));
    assertFalse(dismissed.get());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aReopenedFindingsPopupUsesTheCurrentTheme(Theme theme) throws Exception {
    var site = demoSite();
    SwingUtilities.invokeAndWait(() -> {
      var other = theme == Theme.DARK ? Theme.LIGHT : Theme.DARK;
      StudioTheme.install(other);
      var findings = new AllFindings(site, new LocalCommandRuns(), f -> {}, r -> {});
      var surface = FindingsTestHooks.surface(findings);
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
        assertDoesNotThrow(() -> screenshot(surface, "findings-switched-" + theme.id()));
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
