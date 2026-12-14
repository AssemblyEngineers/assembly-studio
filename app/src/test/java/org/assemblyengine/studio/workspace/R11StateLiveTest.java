package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Round 11, state in one place: what a surface shows follows its source while the engine starts,
/// after a solve, after an outside reload and as soon as the design changes under a Review. The
/// real workspace against the real engine and the Earthworks fixture.
class R11StateLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String SOLVE = "extension.earthworks.action.solve";
  private static final String OUT_OF_DATE = "The design changed after this solve. Solve again.";

  @TempDir Path temporary;

  /// Keyboard focus with no window: it tells the workspace who owns the focus, as a window would.
  private static final class Focus extends DefaultKeyboardFocusManager {
    private Component owner;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    void grant(Component next) {
      var old = owner;
      owner = next;
      if (old != null)
        for (var listener : old.getFocusListeners())
          listener.focusLost(new FocusEvent(old, FocusEvent.FOCUS_LOST, false, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, old));
    }
  }

  private record Live(Path site, WorkspaceView view, LanguageServerSession engine, Focus window) {
    void close() throws Exception {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
      }
    }

    JTextComponent source() throws Exception {
      return edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
    }

    JButton solve() throws Exception {
      return (JButton) edt(() -> named(view, "workspaceSolve"));
    }
  }

  private Live open(Theme theme, UnaryOperator<String> fixtureEdit) throws Exception {
    return open(theme, fixtureEdit, true);
  }

  /// @param selectGrade whether grade is selected once the engine has listed it; without, the
  ///   window opens with the caret where the editor opened grade.ae, at its first line
  private Live open(Theme theme, UnaryOperator<String> fixtureEdit, boolean selectGrade)
      throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to drive the full workspace");
    var copy = temporary.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = copy.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var site = copy.toRealPath();
    var design = site.resolve("grade.ae");
    Files.writeString(design, fixtureEdit.apply(Files.readString(design)));
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    var window = new Focus();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
          var workspace = new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
          workspace.elementInspector().focusRequest(window::grant);
          workspace.toolsForTest().focusRequest(window::grant);
          return workspace;
        });
    var engine = (LanguageServerSession) model.lsp();
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
    await(
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED,
        () -> "The engine did not start: " + engine.state());
    try (var snapshots = Files.list(site.resolve(".ae/snapshots"));
        var registries = Files.list(site.resolve(".ae/registry"))) {
      engine
          .setContext(
              LanguageContext.Change.select(selector(snapshots.toList())),
              LanguageContext.Change.select(selector(registries.toList())))
          .get(60, TimeUnit.SECONDS);
    }
    await(
        () -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")),
        () -> "The engine did not publish grade: " + engine.diagnostics());
    SwingUtilities.invokeAndWait(() -> {
      if (selectGrade) view.reveal("grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    if (selectGrade)
      await(
          () -> edt(() -> view.elementInspector().currentAddress() != null),
          () -> "grade did not become current");
    SwingUtilities.invokeAndWait(() -> {
      // At this width the task slot shows one pane, Site first; these checks work in Inspector.
      view.dockHost().showPane("inspector");
      view.setSize(WINDOW);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
    return new Live(site, view, engine, window);
  }

  /// R10-10 and R10-4: an engine that starts with the caret inside grade keeps grade: the
  /// breadcrumb names it, the Inspector says its details are loading, and the run widget stays in
  /// its place, disabled, saying the engine is starting.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void anEngineThatStartsKeepsTheElementAtTheCaretAndTheRunWidget(Theme theme) throws Exception {
    var live = open(theme, UnaryOperator.identity());
    var view = live.view();
    try {
      var source = live.source();
      var solve = live.solve();
      SwingUtilities.invokeAndWait(() -> {
        live.window().grant(source);
        source.setCaretPosition(source.getText().indexOf("areas"));
      });
      await(
          () -> edt(() -> solve.isVisible() && "Solve grade".equals(solve.getText())),
          () -> "Solve grade did not appear: " + edt(solve::getText));
      var placed = edt(() -> place(view, solve));
      // An engine that never answers stays in its start, as a slow one does for its first minute.
      live.engine().connect(List.of("/bin/sleep", "60"), live.site());
      await(
          () -> live.engine().state() == LanguageServer.State.RELOADING,
          () -> "The new engine did not start: " + live.engine().state());
      await(
          () -> edt(() -> text(view.elementInspector()).contains("Element details loading")),
          () -> "The Inspector did not say grade is loading: " + edt(() -> text(view)));
      Thread.sleep(500);
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        var inspector = text(view.elementInspector());
        assertFalse(inspector.contains("No element selected"), inspector);
        assertTrue(
            inspector.contains("The engine is starting. grade shows when it is ready."), inspector);
        assertEquals("grade", view.selectedElementForTest());
        assertTrue(
            text(view.editorPanel()).contains("grade.ae  ›  grade  ›  earthwork"),
            "The breadcrumb keeps grade: " + text(view.editorPanel()));
        assertTrue(solve.isVisible() && solve.getParent().isVisible(), "Solve keeps its place");
        assertFalse(solve.isEnabled());
        assertEquals("The engine is starting.", solve.getToolTipText());
        assertTrue(
            solve.getAccessibleContext().getAccessibleName().contains("The engine is starting."));
        assertEquals(placed.getLocation(), place(view, solve).getLocation());
      });
      ReviewScreenshotTest.shoot("r11-engine-starting-element", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// R10-4: a landform has no solve of its own; the run widget stays where it was, disabled, and
  /// names the element that solves it, as the preview does.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aLandformKeepsTheRunWidgetAndNamesItsSolver(Theme theme) throws Exception {
    var live = open(theme, UnaryOperator.identity());
    var view = live.view();
    try {
      var solve = live.solve();
      await(
          () -> edt(() -> solve.isVisible() && "Solve grade".equals(solve.getText())),
          () -> "Solve grade did not appear: " + edt(solve::getText));
      var placed = edt(() -> place(view, solve));
      SwingUtilities.invokeAndWait(() -> view.reveal("berm"));
      await(
          () -> edt(() -> "berm is solved with grade.".equals(solve.getToolTipText())),
          () -> "Solve did not name berm's solver: " + edt(solve::getToolTipText));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertTrue(solve.isVisible() && solve.getParent().isVisible(), "Solve keeps its place");
        assertFalse(solve.isEnabled());
        assertEquals("Solve", solve.getText());
        assertEquals(
            "Solve. berm is solved with grade.", solve.getAccessibleContext().getAccessibleName());
        assertEquals(placed.getLocation(), place(view, solve).getLocation());
      });
      ReviewScreenshotTest.shoot("r11-landform-run-widget", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void indentedDeclarationsLoadInTheInspectorAndReview(Theme theme) throws Exception {
    var live = open(theme, R11StateLiveTest::indentedDeclarations, false);
    var view = live.view();
    var inspector = view.elementInspector();
    try {
      var review = ReviewAddresses.Source.of(live.engine());
      var elements = review.elements();
      assertEquals(
          List.of("cells", "earthwork", "landform", "terrace_edge", "water_body"),
          elements.stream().map(LanguageServer.Element::kind).sorted().toList());
      for (var name : List.of("grade", "line", "pond", "marker", "berm")) {
        var element =
            elements.stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow();
        assertEquals(name.equals("berm") ? 4 : 2, element.firstCharacter());
        SwingUtilities.invokeAndWait(() -> {
          var tree = WorkspaceTestSupport.component(view, JTree.class);
          var row = SiteTreeTest.path(tree, "element:" + name);
          tree.expandPath(row.getParentPath());
          tree.setSelectionPath(row);
        });
        await(
            () ->
                edt(() -> {
                  var loaded = inspector.currentMembers();
                  return (loaded != null && name.equals(loaded.members().element().name()))
                      || text(inspector).contains("settings for " + name + ".");
                }),
            () -> "The Inspector did not load " + name + ": " + edt(() -> text(inspector)));
        var loaded = edt(inspector::currentMembers);
        assertNotNull(loaded, edt(() -> text(inspector)));
        assertEquals(name, loaded.members().element().name());
        assertEquals(element.first(), loaded.target().start().line());
        assertEquals(element.firstCharacter(), loaded.target().start().character());
        assertFalse(loaded.members().members().isEmpty());
        var snapshot = loaded.members().retained().snapshot();
        assertEquals(loaded.members(), review.members(element, snapshot).get(10, TimeUnit.SECONDS));
      }
      var solve = live.solve();
      await(
          () -> edt(() -> "berm is solved with grade.".equals(solve.getToolTipText())),
          () ->
              "Solve did not name berm's solver: "
                  + edt(solve::getToolTipText)
                  + "; findings: "
                  + live.engine().diagnostics());
      ReviewScreenshotTest.shoot("r12-indented-landform-inspector", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  private static String indentedDeclarations(String design) {
    return design
            .replace("earthwork grade {", "  earthwork grade {")
            .replace("landform berm {", "    landform berm {")
        + """

          terrace_edge line {
            points = [[4, 0, 4], [8, 0, 4]]
            level = -61
          }

          water_body pond {
            shape = lake
            points = [[11, 0, 11], [13, 0, 11], [13, 0, 13]]
            level = -61
            depth = 1
          }

          cells marker {
            box = { min = [1, -60, 1] max = [1, -60, 1] }
            block = "minecraft:stone"
          }
        """;
  }

  /// R10-5 and R10-12: with the caret outside every element, a change written outside Studio
  /// reloads the file and the split stays where it was; the preview's sentence speaks of the design
  /// it shows, which has a solved result, not of a solve that was never made.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void anOutsideReloadKeepsTheSplitAndThePreviewSpeaksOfTheShownDesign(Theme theme)
      throws Exception {
    var live =
        open(
            theme,
            text ->
                text.replace("fits = [berm]", "fits = [berm]\n  cut_slope = 1/2")
                    + "\n# site notes\n");
    var view = live.view();
    try {
      var source = live.source();
      await(
          () -> live.engine().diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed()),
          () -> "The engine did not say grade needs a solve: " + live.engine().diagnostics());
      SwingUtilities.invokeAndWait(() -> {
        live.window().grant(source);
        source.setCaretPosition(source.getDocument().getLength());
      });
      await(
          () ->
              edt(() ->
                  view.elementInspector().currentAddress() == null
                      && text(view.elementInspector()).contains("No element selected")),
          () -> "The Inspector did not empty: " + edt(() -> text(view.elementInspector())));
      Thread.sleep(500);
      var placed =
          edt(() -> {
            for (int pass = 0; pass < 4; pass++) layout(view);
            return new Rectangle[] {
              bounds(view.editorPanel(), view), bounds(view.view3dPane(), view)
            };
          });
      await(
          () -> edt(() -> texts(view.view3dPane()).contains("Select an element to see its cells.")),
          () -> "The preview did not speak of the shown design: " + edt(() -> texts(view)));
      assertFalse(edt(() -> texts(view.view3dPane()).contains("Solve to make cells.")));
      ReviewScreenshotTest.shoot("r11-caret-outside-solved-design", theme, view, WINDOW);

      var grade = live.site().resolve("grade.ae");
      Files.writeString(grade, Files.readString(grade) + "# external change 1\n");
      await(
          () -> edt(() -> source.getText().contains("# external change 1")),
          () -> "The outside change did not reload");
      Thread.sleep(1500);
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertNull(view.selectedElementForTest(), "A reload is no navigation");
        assertEquals(placed[0], bounds(view.editorPanel(), view), "the editor stays put");
        assertEquals(placed[1], bounds(view.view3dPane(), view), "the preview stays put");
      });
      ReviewScreenshotTest.shoot("r11-outside-reload-split", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Whether Review's notice row says its solve is out of date.
  private static boolean outOfDateShown(WorkspaceView view) {
    var banner = named(view.proposals().pane(), "reviewSolveOutOfDate");
    return banner != null
        && banner.isVisible()
        && banner.getParent().isVisible()
        && OUT_OF_DATE.equals(
            ((javax.swing.JComponent) named(banner, "bannerHeadline"))
                .getAccessibleContext()
                .getAccessibleName()
                .strip());
  }

  /// R10-9: Review says it is out of date as soon as the design changes after the solve, before
  /// Accept is pressed, and offers Solve, which replaces the out-of-date result.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void reviewSaysItIsOutOfDateAsSoonAsTheDesignChanges(Theme theme) throws Exception {
    var live = open(theme, UnaryOperator.identity());
    var view = live.view();
    try {
      var source = live.source();
      SwingUtilities.invokeAndWait(() -> {
        int at = source.getText().indexOf("level = -60");
        assertTrue(at >= 0);
        source.select(at, at + "level = -60".length());
        source.replaceSelection("level = -61");
        view.reveal("grade");
      });
      await(
          () -> live.engine().diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed()),
          () -> "The engine did not report the edit: " + live.engine().diagnostics());
      runWhenAvailable(view, SOLVE);
      await(
          () -> edt(() -> view.proposals().isOpen() && !view.proposals().busy()),
          () -> "The solve did not open Review: " + state(view));
      await(
          () -> edt(() -> view.unavailableReason(ProposalController.ACCEPT) == null),
          () -> "Accept never became available: " + state(view));
      assertFalse(edt(() -> outOfDateShown(view)));
      SwingUtilities.invokeAndWait(() -> {
        // The caret stays in grade, so the run widget keeps solving it.
        ((javax.swing.JTextArea) source).insert("# later\n", source.getDocument().getLength());
      });
      await(
          () -> edt(() -> outOfDateShown(view)),
          () ->
              "Review did not say it is out of date: " + edt(() -> texts(view.proposals().pane())));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertTrue(view.proposals().isOpen(), "Review stays open to show what changed");
        assertEquals(OUT_OF_DATE, view.unavailableReason(ProposalController.ACCEPT));
        var accept = (JButton) named(view.proposals().pane(), "reviewSolveAccept");
        assertFalse(accept.isEnabled());
        var again = (JButton) named(view.proposals().pane(), "reviewSolveAgain");
        assertNotNull(again);
        assertTrue(again.isShowing() || again.isVisible());
        assertEquals("Solve", again.getText());
      });
      ReviewScreenshotTest.shoot("r11-review-out-of-date", theme, view, WINDOW);
      // The banner's Solve runs what the run widget runs, once the module offers it again.
      await(
          () ->
              edt(() -> {
                var again = (JButton) named(view.proposals().pane(), "reviewSolveAgain");
                return SOLVE.equals(again.getClientProperty("studio.actionId"))
                    && again.isEnabled()
                    && view.unavailableReason(SOLVE) == null;
              }),
          () -> "Review's Solve did not become available: " + state(view));
      ReviewScreenshotTest.shoot("r11-review-out-of-date-solve-ready", theme, view, WINDOW);
      var clicks = new java.util.concurrent.atomic.AtomicInteger();
      ReviewScreenshotTest.shoot(
          "r11-review-out-of-date-reloading",
          theme,
          view,
          WINDOW,
          () -> {
            var again = (JButton) named(view.proposals().pane(), "reviewSolveAgain");
            again.addActionListener(event -> clicks.incrementAndGet());
            view.selectElementForTest(null);
            var reason = (JTextComponent) named(view.proposals().pane(), "reviewSolveAgainReason");
            assertEquals("Select an element to solve it.", reason.getText());
            view.selectElementForTest("grade");
            assertFalse(again.isEnabled(), "Reload must disable Solve until the module is ready");
            assertTrue(reason.isVisible(), "The reason for waiting must be visible");
            assertEquals("Loading grade. Solve is offered when it has loaded.", reason.getText());
            assertEquals(again.getToolTipText(), reason.getText());
            assertEquals(again.getAccessibleContext().getAccessibleDescription(), reason.getText());
            var runSolve = (JButton) named(view, "workspaceSolve");
            assertFalse(runSolve.isEnabled());
            assertEquals(reason.getText(), runSolve.getToolTipText());
            assertEquals(
                "Solve. " + reason.getText(), runSolve.getAccessibleContext().getAccessibleName());
            assertFalse(reason.getText().contains("Select an element to solve"));
            again.doClick(0);
            assertEquals(0, clicks.get(), "A disabled button does not dispatch a Solve");
          });
      await(
          () ->
              edt(() -> {
                var again = (JButton) named(view.proposals().pane(), "reviewSolveAgain");
                if (!SOLVE.equals(again.getClientProperty("studio.actionId"))
                    || !again.isEnabled()
                    || view.unavailableReason(SOLVE) != null) return false;
                again.doClick(0);
                assertEquals(1, clicks.get(), "The enabled button must dispatch the click");
                return true;
              }),
          () -> "Review's Solve did not become available after reloading: " + state(view));
      await(
          () ->
              edt(() ->
                  view.proposals().isOpen()
                      && !view.proposals().busy()
                      && view.unavailableReason(ProposalController.ACCEPT) == null
                      && !outOfDateShown(view)),
          () -> "Solving again did not replace the out-of-date result: " + state(view));
    } finally {
      live.close();
    }
  }

  /// Solve keeps targeting the element the builder last selected, as a run configuration persists.
  /// With nothing ever selected in the window it has nothing to solve; once grade was selected, the
  /// caret on a comment line leaves the run widget reading Solve grade, and pressing it selects
  /// grade in the Inspector and the preview, leaves the caret where it is and solves grade.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void solveKeepsTargetingTheElementLastSelected(Theme theme) throws Exception {
    var live =
        open(theme, text -> "# site notes\n" + text.replace("level = -60", "level = -61"), false);
    var view = live.view();
    try {
      var source = live.source();
      var solve = live.solve();
      await(
          () ->
              edt(() ->
                  solve.isVisible()
                      && "Select an element to solve it.".equals(solve.getToolTipText())),
          () -> "Solve did not wait for a first element: " + edt(solve::getToolTipText));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertNull(view.selectedElementForTest());
        assertEquals("Solve", solve.getText());
        assertFalse(solve.isEnabled());
      });
      ReviewScreenshotTest.shoot("r11-solve-never-selected", theme, view, WINDOW);

      SwingUtilities.invokeAndWait(() -> {
        live.window().grant(source);
        source.setCaretPosition(source.getText().indexOf("areas"));
      });
      await(
          () ->
              edt(() ->
                  "Solve grade".equals(solve.getText())
                      && SOLVE.equals(solve.getClientProperty("studio.actionId"))),
          () -> "Solve grade did not appear: " + edt(solve::getText));
      var placed = edt(() -> place(view, solve));
      SwingUtilities.invokeAndWait(() -> source.setCaretPosition(3));
      await(
          () ->
              edt(() ->
                  view.elementInspector().currentAddress() == null
                      && text(view.elementInspector()).contains("No element selected")),
          () -> "The Inspector did not empty: " + edt(() -> text(view.elementInspector())));
      Thread.sleep(500);
      int caret = edt(source::getCaretPosition);
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertNull(view.selectedElementForTest());
        assertEquals("Solve grade", solve.getText());
        assertTrue(solve.isEnabled());
        assertEquals("solve.last-element", solve.getClientProperty("studio.actionId"));
        assertEquals("Selects grade and solves it.", solve.getToolTipText());
        assertEquals(
            "Solve grade. Selects grade and solves it.",
            solve.getAccessibleContext().getAccessibleName());
        assertEquals(placed.getLocation(), place(view, solve).getLocation());
      });
      ReviewScreenshotTest.shoot("r11-solve-last-element", theme, view, WINDOW);

      SwingUtilities.invokeAndWait(() -> {
        solve.doClick(0);
        assertEquals("grade", view.selectedElementForTest());
        assertEquals("grade", view.view3dPane().sliceView().selected());
        assertEquals(caret, source.getCaretPosition(), "Solve leaves the caret where it is");
      });
      await(
          () ->
              edt(() ->
                  view.elementInspector().currentAddress() != null
                      && "grade".equals(view.elementInspector().shownElement())),
          () -> "The Inspector did not show grade: " + edt(() -> text(view.elementInspector())));
      await(
          () -> edt(() -> view.proposals().isOpen() && !view.proposals().busy()),
          () -> "Solve grade did not solve grade: " + state(view));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("grade", view.selectedElementForTest());
        assertEquals(caret, source.getCaretPosition(), "Solve leaves the caret where it is");
      });
      ReviewScreenshotTest.shoot("r11-solve-last-element-solved", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Reopening a site puts its window back where it was and at its size, through the state the
  /// workspace saves for the site: kept inside the screen it was on, and placed as a new window is
  /// when that screen is gone.
  @Test
  void reopeningASiteRestoresItsWindowOnTheScreenItWasOn() throws Exception {
    var laptop =
        new WindowPlacement.Screen(new Rectangle(0, 0, 1512, 982), new Rectangle(0, 33, 1512, 949));
    var display =
        new WindowPlacement.Screen(
            new Rectangle(1512, -200, 2560, 1440), new Rectangle(1512, -175, 2560, 1415));
    var placed = new Rectangle(1700, -100, 1600, 1000);
    var live = open(Theme.DARK, UnaryOperator.identity());
    try {
      assertNull(
          edt(() -> live.view().savedWindowBounds(List.of(laptop, display))),
          "A site opened for the first time has no saved place");
      SwingUtilities.invokeAndWait(
          () -> live.view().windowPlaced(() -> placed, () -> List.of(laptop, display)));
    } finally {
      live.close();
    }
    SiteStateStore.flushWrites().get(10, TimeUnit.SECONDS);
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    var states = preferences.siteStatesDirectory();
    assertEquals(
        new SiteState.Window(
            new SiteState.Bounds(1700, -100, 1600, 1000),
            new SiteState.Bounds(1512, -200, 2560, 1440)),
        SiteStateStore.open(states, live.site()).load().window());
    var other = Files.createDirectories(temporary.resolve("other"));
    assertNull(SiteMemory.prepare(states, other).saved().window(), "The place is the site's own");

    var reopened =
        edt(() ->
            new WorkspaceView(
                DemoSite.openLocal(live.site()), path -> {}, t -> {}, null, preferences));
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(placed, reopened.savedWindowBounds(List.of(laptop, display)));
        // The Dock grew on the display: the window shrinks to what is left of it.
        var docked =
            new WindowPlacement.Screen(display.bounds(), new Rectangle(1512, -175, 2560, 900));
        assertEquals(
            new Rectangle(1700, -175, 1600, 900),
            reopened.savedWindowBounds(List.of(laptop, docked)));
        // The display is gone: the window opens where a new window does.
        assertNull(reopened.savedWindowBounds(List.of(laptop)));
      });
    } finally {
      SwingUtilities.invokeAndWait(reopened::dispose);
    }
  }

  private static void runWhenAvailable(WorkspaceView view, String id) throws Exception {
    await(
        () ->
            edt(() -> {
              if (view.unavailableReason(id) != null) return false;
              view.run(id);
              return true;
            }),
        () -> id + " stayed unavailable: " + state(view));
  }

  private static String state(WorkspaceView view) throws Exception {
    return edt(() ->
        "review open="
            + view.proposals().isOpen()
            + ", busy="
            + view.proposals().busy()
            + ", Solve: "
            + view.unavailableReason(SOLVE)
            + ", Accept: "
            + view.unavailableReason(ProposalController.ACCEPT)
            + ", status: "
            + statusText(view));
  }

  private static String statusText(WorkspaceView view) {
    var text = new StringBuilder();
    collectLabels(view.statusBar(), text);
    return text.toString();
  }

  private static void collectLabels(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collectLabels(child, text);
  }

  private static String selector(List<Path> entries) {
    return entries.stream()
        .map(path -> path.getFileName().toString())
        .filter(name -> name.endsWith(".json"))
        .findFirst()
        .orElseThrow()
        .substring(0, 12);
  }

  private static Rectangle place(Component root, Component component) {
    layout((Container) root);
    return bounds(component, root);
  }

  private static Rectangle bounds(Component component, Component root) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);
  }

  /// The visible texts under `root`, one per component.
  private static List<String> texts(Component root) {
    var found = new java.util.ArrayList<String>();
    collectTexts(root, found);
    return found;
  }

  private static void collectTexts(Component root, List<String> into) {
    if (!root.isVisible()) return;
    if (root instanceof JTextComponent text) into.add(text.getText());
    else if (root instanceof JLabel label && label.getText() != null) into.add(label.getText());
    else if (root instanceof JButton button) into.add(button.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) collectTexts(child, into);
  }

  private static String text(Component component) {
    if (component == null) return "<missing>";
    return String.join(" | ", texts(component));
  }

  private static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private interface Condition {
    boolean ready() throws Exception;
  }

  private interface Message {
    String text() throws Exception;
  }

  private static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      Thread.sleep(20);
    }
  }
}
