package org.assemblyengine.studio.workspace.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.FocusEvent;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.State;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.ExtensionUiFixture;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the person set in the Findings tab is still there after they look at the Run tab.
class FindingsDrawerStateTest {
  private static DemoSite site() throws Exception {
    return DemoSite.open(
        Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
  }

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static void gain(Component control) {
    for (var listener : control.getFocusListeners())
      listener.focusGained(new FocusEvent(control, FocusEvent.FOCUS_GAINED));
  }

  /// The drawer shows one tab at a time, as the workspace's card layout does.
  private record Drawer(JPanel cards, AllFindings findings, Runnable reveal) {
    void showRun() {
      ((CardLayout) cards.getLayout()).show(cards, "run");
    }

    void showFindings() {
      ((CardLayout) cards.getLayout()).show(cards, "findings");
      findings.show(new JPanel());
    }
  }

  private static Drawer drawer(DemoSite site) {
    var findings = new AllFindings(site, new LocalCommandRuns(), f -> {}, run -> {});
    var cards = new JPanel(new CardLayout());
    cards.add(new JPanel(), "run");
    cards.add(findings.pane(() -> {}), "findings");
    return new Drawer(cards, findings, () -> {});
  }

  /// With no engine running, an empty list says nothing about the design: it must not read as a
  /// clean result.
  @Test
  void anEmptyListWithNoEngineDoesNotSayTheDesignIsClean(@TempDir Path directory) throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site = {}\n");
    var words = emptyListWords(DemoSite.openLocal(directory));
    assertFalse(words.contains("nothing to report"), words);
    assertTrue(words.contains("engine is not running"), words);
  }

  /// The sample's findings come from its recording, so the filter's Live must not suggest that an
  /// edit is checked. A local site is checked as it is edited, so its sources keep the word.
  @Test
  void theSampleSaysItsFindingsAreRecordedAndALocalSiteDoesNot(@TempDir Path directory)
      throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site = {}\n");
    var local = DemoSite.openLocal(directory);
    var sample = site();
    SwingUtilities.invokeAndWait(() -> {
      var drawer = drawer(sample);
      var sources = WorkspaceTestSupport.component(drawer.cards(), JComboBox.class);
      assertEquals("Recorded", sources.getSelectedItem());
      assertEquals(AllFindings.RECORDED, sources.getToolTipText());
      var checked = WorkspaceTestSupport.component(drawer(local).cards(), JComboBox.class);
      assertEquals("Live and saved", checked.getSelectedItem());
      assertNull(checked.getToolTipText());
    });
  }

  /// The edit that clears the last finding empties the list before the engine has checked it.
  @Test
  void anEmptyListDuringACheckSaysTheEngineIsStillChecking(@TempDir Path directory)
      throws Exception {
    for (var state : List.of(State.READY, State.PAUSED)) {
      var words = emptyListWords(site(directory, state, true, Optional.empty()));
      assertFalse(words.contains("nothing to report"), words);
      assertTrue(words.contains("still checking"), words);
    }
  }

  @Test
  void anEmptyListAfterAStoppedCheckSaysWhyItStopped(@TempDir Path directory) throws Exception {
    var stop = new LanguageServer.CheckStop("The design check was stopped.", "cancelled", true);
    for (var state : List.of(State.READY, State.PAUSED)) {
      var words = emptyListWords(site(directory, state, false, Optional.of(stop)));
      assertFalse(words.contains("nothing to report"), words);
      assertTrue(words.contains(stop.sentence()), words);
    }
  }

  @Test
  void anEmptyListAfterAFinishedCheckSaysTheDesignIsClean(@TempDir Path directory)
      throws Exception {
    var words = emptyListWords(site(directory, State.READY, false, Optional.empty()));
    assertTrue(words.contains("nothing to report"), words);
  }

  private static DemoSite site(
      Path directory, State state, boolean checking, Optional<LanguageServer.CheckStop> stop) {
    var unavailable = new UnavailableLanguageServer();
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> state;
                      case "checkingDesign" -> checking;
                      case "checkStop" -> stop;
                      default -> method.invoke(unavailable, args);
                    });
    return DemoSiteFixture.localWithFakeLanguage(directory, language, List.of());
  }

  private static String emptyListWords(DemoSite site) throws Exception {
    var words = new StringBuilder();
    SwingUtilities.invokeAndWait(() -> {
      var drawer = drawer(site);
      drawer.findings().refresh();
      var empty = (Container) ExtensionUiFixture.named(drawer.cards(), "findingsEmpty");
      for (var part : empty.getComponents())
        if (part instanceof JLabel label) words.append(label.getText()).append('\n');
    });
    return words.toString();
  }

  @Test
  void theFilterTheSourceAndTheSelectionSurviveSwitchingToRunAndBack() throws Exception {
    var site = site();
    SwingUtilities.invokeAndWait(() -> {
      var drawer = drawer(site);
      var findings = drawer.findings();
      var pane = drawer.cards();
      var query = WorkspaceTestSupport.component(pane, JTextField.class);
      var sources = WorkspaceTestSupport.component(pane, JComboBox.class);
      var yard = findings.live().getLast();
      query.setText("plots");
      sources.setSelectedItem("Recorded design");
      assertTrue(findings.select(yard));
      var before = findings.filter();

      drawer.showRun();
      drawer.showFindings();

      assertEquals("plots", query.getText());
      assertEquals("Recorded design", sources.getSelectedItem());
      assertEquals(before, findings.filter());
      assertEquals(yard, findings.selectedFinding());
      assertEquals(yard, findings.selectedLiveFinding());
    });
  }

  @Test
  void focusReturnsToTheFilterTheyWereTypingIn() throws Exception {
    var site = site();
    SwingUtilities.invokeAndWait(() -> {
      var drawer = drawer(site);
      var query = WorkspaceTestSupport.component(drawer.cards(), JTextField.class);
      var list = WorkspaceTestSupport.component(drawer.cards(), JList.class);
      assertSame(list, drawer.findings().returnTarget());
      gain(query);
      drawer.showRun();
      drawer.showFindings();
      assertSame(query, drawer.findings().returnTarget());
      gain(list);
      assertSame(list, drawer.findings().returnTarget());
    });
  }

  /// The demo's saved plan warns about a view and names no file. It must be listed and counted like
  /// any other finding: leaving it out would say the plan has no warning.
  @Test
  void aFindingWithNoPlaceToOpenIsListedAndSaysSo() throws Exception {
    var site = site();
    SwingUtilities.invokeAndWait(() -> {
      var findings = drawer(site).findings();
      var warning =
          Findings.of(site, Findings.Source.PLAN).stream()
              .filter(finding -> finding.sourceLocation() == null)
              .findFirst()
              .orElseThrow();
      var row = new AllFindings.Row(warning, "Saved plan", null);
      assertEquals(AllFindings.Route.NONE, row.route());
      assertTrue(findings.select(warning), "the warning is in the list");
      assertTrue(findings.countChips().contains("1 warning"), findings.countChips()::toString);
      assertTrue(row.earlierNote().contains("names no place to open"), row.earlierNote());
    });
  }

  @Test
  void onlyAFindingFromAnEarlierResultSaysItMayBeOutOfDate() throws Exception {
    var site = site();
    SwingUtilities.invokeAndWait(() -> {
      var drawer = drawer(site);
      var live = drawer.findings().live().getFirst();
      assertNull(new AllFindings.Row(live, "Live", null).earlierNote());
      var saved = savedFinding();
      var earlier = new AllFindings.Row(saved, "Earlier check", null);
      assertTrue(earlier.earlierNote().startsWith("From an earlier check."), earlier.earlierNote());
      assertTrue(earlier.earlierNote().contains("may have changed since"));
      assertTrue(
          new AllFindings.Row(saved, "Saved plan", null)
              .earlierNote()
              .startsWith("From a saved result."));
    });
  }

  private static Findings.Finding savedFinding() {
    return new Findings.Finding(
        "Plan", "warning", "AE7001", "no_cells", "no_cells", "No cells.", "Saved plan", null);
  }

  @Test
  void aSavedFindingWithNeitherASourceNorARunHasNoRoute() {
    var finding =
        new Findings.Finding(
            "Plan", "warning", "AE7001", "no_cells", "no_cells", "No cells.", "Saved plan", null);
    assertEquals(
        AllFindings.Route.NONE, new AllFindings.Row(finding, "Earlier check", null).route());
  }
}
