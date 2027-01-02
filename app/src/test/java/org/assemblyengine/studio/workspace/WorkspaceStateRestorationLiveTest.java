package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.WindowPlacement;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercises the workspace with Engine and Earthworks. Selection, solve controls and the preview
/// retain their context across engine startup and external edits. Reopening a site restores its
/// saved window bounds.
class WorkspaceStateRestorationLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final String SOLVE = "extension.earthworks.action.solve";
  private static final String OUT_OF_DATE = "The design changed after this solve. Solve again.";
  private static final String BERM_SOLVE_REASON = "Select bay.grade for bay.berm’s solve controls.";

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
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    fixture.editDesign(fixtureEdit);
    var model = fixture.world();
    var window = new Focus();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
          var workspace =
              WorkspaceView.of(model)
                  .changeTheme(t -> {})
                  .preferences(fixture.preferences())
                  .build();
          InspectorTestHooks.focusRequest(workspace.elementInspector(), window::grant);
          DrawingTestHooks.focusRequest(workspace.toolsForTest(), window::grant);
          return workspace;
        });
    var live = new Live(fixture.site(), view, (LanguageServerSession) model.lsp(), window);
    try {
      loadWorkspace(live, fixture, selectGrade);
      return live;
    } catch (Exception | Error failure) {
      try {
        live.close();
      } catch (Exception | Error cleanup) {
        failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }

  private static void loadWorkspace(
      Live live, EarthworksWorkspaceFixture fixture, boolean selectGrade) throws Exception {
    var view = live.view();
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().open(EarthworksWorkspaceFixture.WORLD_DESIGN, 1, 1));
    EngineWaits.awaitResponsive(live.engine(), 90);
    fixture.worldInputs().select(live.engine());
    EarthworksWorkspaceFixture.awaitWorldGrade(live.engine(), 90);
    SwingUtilities.invokeAndWait(() -> {
      if (selectGrade) view.reveal("bay.grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    if (selectGrade) {
      SwingTestSignals.awaitState(
          () -> view.elementInspector().currentAddress() != null, "grade to become current", 90);
    }
    SwingUtilities.invokeAndWait(() -> {
      // The task slot starts with Site at this width. Inspect the same pane in every theme.
      view.dockHost().showPane("inspector");
      view.setSize(WINDOW);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
  }

  /// The element at the caret stays selected during engine startup. The breadcrumb names it,
  /// Inspector reports that its details are loading, and the disabled run control stays in place.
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
          () -> edt(() -> solve.isVisible() && "Solve bay.grade".equals(solve.getText())),
          () -> "Solve bay.grade did not appear: " + edt(solve::getText));
      var placed = edt(() -> place(view, solve));
      // An engine that never answers stays in its start, as a slow one does for its first minute.
      live.engine().connect(List.of("/bin/sleep", "60"), live.site());
      await(
          () -> live.engine().state() == LanguageServer.State.RELOADING,
          () -> "The new engine did not start: " + live.engine().state());
      await(
          () -> edt(() -> text(view.elementInspector()).contains("Element details loading")),
          () -> "The Inspector did not say grade is loading: " + edt(() -> text(view)));
      SwingTestSignals.awaitState(
          () -> "The engine is starting.".equals(solve.getToolTipText()),
          "Solve to show that the engine is starting");
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        var inspector = text(view.elementInspector());
        assertFalse(inspector.contains("No element selected"), inspector);
        assertTrue(
            inspector.contains("The engine is starting. bay.grade shows when it is ready."),
            inspector);
        assertEquals("bay.grade", view.selectedElementForTest());
        assertTrue(
            text(view.editorPanel()).contains("bay/grade.ae  ›  bay.grade  ›  earthwork"),
            "The breadcrumb keeps grade: " + text(view.editorPanel()));
        assertTrue(solve.isVisible() && solve.getParent().isVisible(), "Solve keeps its place");
        assertFalse(solve.isEnabled());
        assertEquals("The engine is starting.", solve.getToolTipText());
        assertTrue(
            solve.getAccessibleContext().getAccessibleName().contains("The engine is starting."));
        assertEquals(placed.getLocation(), place(view, solve).getLocation());
      });
      ReviewScreenshotTest.shoot("engine-starting-with-selected-element", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// A landform uses another element's solve. Its run control stays in place and is disabled, and
  /// both the control and preview name the element that solves it.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aLandformKeepsTheRunWidgetAndNamesItsSolver(Theme theme) throws Exception {
    var live = open(theme, UnaryOperator.identity());
    var view = live.view();
    try {
      var solve = live.solve();
      await(
          () -> edt(() -> solve.isVisible() && "Solve bay.grade".equals(solve.getText())),
          () -> "Solve bay.grade did not appear: " + edt(solve::getText));
      assertTrue(
          edt(() ->
              view.elementInspector()
                  .currentMembers()
                  .members()
                  .solved()
                  .containsValue(SolveState.CURRENT)),
          "The saved grade solve is current");
      var placed = edt(() -> place(view, solve));
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.berm"));
      await(
          () -> edt(() -> BERM_SOLVE_REASON.equals(solve.getToolTipText())),
          () -> "Solve did not name berm's solver: " + edt(solve::getToolTipText));
      var preview = view.view3dPane();
      await(
          () -> edt(() -> named(preview, "previewSolvingElements") != null),
          () -> "The preview did not show where to find the current solve controls");
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertTrue(solve.isVisible() && solve.getParent().isVisible(), "Solve keeps its place");
        assertFalse(solve.isEnabled());
        assertEquals("Solve", solve.getText());
        assertEquals(
            "Solve. " + BERM_SOLVE_REASON, solve.getAccessibleContext().getAccessibleName());
        var ownerNotice = (JTextComponent) named(preview, "previewSolvingElements");
        assertEquals("Go to bay.grade for this element’s solve controls.", ownerNotice.getText());
        assertEquals(placed.getLocation(), place(view, solve).getLocation());
      });
      ReviewScreenshotTest.shoot("landform-run-widget", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void severalEarthworksCanProvideSolveControlsForOneLandform(Theme theme) throws Exception {
    var live =
        open(
            theme,
            design ->
                design
                    + """

                    earthwork finish {
                      areas = [{ box = { min = [4, -64, 4] max = [10, -56, 10] } }]
                      replant = none
                      fits = [berm]
                    }
                    """);
    var view = live.view();
    var preview = view.view3dPane();
    try {
      var solve = live.solve();
      String reason = "Select bay.grade or bay.finish for bay.berm’s solve controls.";
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.berm"));
      await(
          () -> edt(() -> reason.equals(solve.getToolTipText())),
          () -> "Solve did not name both earthworks: " + edt(solve::getToolTipText));
      await(
          () -> edt(() -> named(preview, "previewSolvingElements") != null),
          () -> "The preview did not show both earthworks: " + live.engine().diagnostics());
      ReviewScreenshotTest.shoot(
          "landform-solving-elements-narrow",
          theme,
          preview,
          new Dimension(250, 520),
          () -> {
            assertFalse(solve.isEnabled());
            assertEquals("Solve. " + reason, solve.getAccessibleContext().getAccessibleName());
            assertNarrowSolveOwnerNotice(preview);
          });
    } finally {
      live.close();
    }
  }

  private static void assertNarrowSolveOwnerNotice(Container preview) {
    var sentence = (JTextComponent) named(preview, "previewSolvingElements");
    var action = (JButton) named(preview, "previewGoToSolvingElement");
    assertEquals(
        "Go to bay.grade or bay.finish for this element’s solve controls.", sentence.getText());
    assertEquals(sentence.getText(), sentence.getAccessibleContext().getAccessibleName());
    assertEquals("Go to element…", action.getText());
    assertEquals(action.getText(), action.getAccessibleContext().getAccessibleName());
    assertEquals("scene.go-to-solving-element", action.getClientProperty("studio.actionId"));
    assertTrue(action.isFocusable());
    assertTrue(sentence.getHeight() > sentence.getFontMetrics(sentence.getFont()).getHeight());
    assertEquals(sentence.getHeight(), sentence.getPreferredSize().height);
    assertEquals(new Rectangle(sentence.getSize()), sentence.getVisibleRect());
    assertEquals(new Rectangle(action.getSize()), action.getVisibleRect());
    assertFalse(bounds(sentence, preview).intersects(bounds(action, preview)));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void indentedDeclarationsLoadInTheInspectorAndReview(Theme theme) throws Exception {
    var live = open(theme, WorkspaceStateRestorationLiveTest::indentedDeclarations, false);
    var view = live.view();
    var inspector = view.elementInspector();
    try {
      var review = ReviewTestHooks.AddressSource.of(live.engine());
      var elements = review.elements();
      assertEquals(
          List.of("cells", "earthwork", "landform", "terrace_edge", "water_body"),
          elements.stream().map(LanguageServer.Element::kind).sorted().toList());
      for (var name : List.of("bay.grade", "bay.line", "bay.pond", "bay.marker", "bay.berm")) {
        var element =
            elements.stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow();
        assertEquals(name.equals("bay.berm") ? 4 : 2, element.firstCharacter());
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
          () -> edt(() -> BERM_SOLVE_REASON.equals(solve.getToolTipText())),
          () ->
              "Solve did not name berm's solver: "
                  + edt(solve::getToolTipText)
                  + "; findings: "
                  + live.engine().diagnostics());
      ReviewScreenshotTest.shoot("indented-landform-inspector", theme, view, WINDOW);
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

  /// With the caret outside every element, reloading a change from disk preserves the split. The
  /// preview describes the solved result it still shows.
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
      await(
          () -> edt(() -> texts(view.view3dPane()).contains("Select an element to see its cells.")),
          () -> "The preview did not speak of the shown design: " + edt(() -> texts(view)));
      var placed =
          edt(() -> {
            for (int pass = 0; pass < 4; pass++) layout(view);
            return new Rectangle[] {
              bounds(view.editorPanel(), view), bounds(view.view3dPane(), view)
            };
          });
      assertFalse(edt(() -> texts(view.view3dPane()).contains("Solve to make cells.")));
      ReviewScreenshotTest.shoot("caret-outside-solved-design", theme, view, WINDOW);

      var grade = live.site().resolve(EarthworksWorkspaceFixture.WORLD_DESIGN);
      var engine = live.engine();
      var beforeReload = engine.fileVersions();
      Files.writeString(grade, Files.readString(grade) + "# external change 1\n");
      await(
          () -> edt(() -> source.getText().contains("# external change 1")),
          () -> "The outside change did not reload");
      EngineWaits.await(
          engine,
          () ->
              !beforeReload.equals(engine.fileVersions())
                  && engine.fileVersions().equals(engine.elementVersions())
                  && !engine.checkingDesign(),
          Duration.ofSeconds(90),
          () ->
              "The engine did not check the reloaded design: "
                  + engine.fileVersions()
                  + " published as "
                  + engine.elementVersions());
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertNull(view.selectedElementForTest(), "A reload is no navigation");
        assertEquals(placed[0], bounds(view.editorPanel(), view), "the editor stays put");
        assertEquals(placed[1], bounds(view.view3dPane(), view), "the preview stays put");
      });
      ReviewScreenshotTest.shoot("external-reload-preserves-split", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Whether Review's notice row says its solve is out of date.
  private static boolean outOfDateShown(WorkspaceView view) {
    var banner = named(proposals(view.proposals()).pane().component(), "reviewSolveOutOfDate");
    return banner != null
        && banner.isVisible()
        && banner.getParent().isVisible()
        && OUT_OF_DATE.equals(
            ((javax.swing.JComponent) named(banner, "bannerHeadline"))
                .getAccessibleContext()
                .getAccessibleName()
                .strip());
  }

  /// A design edit makes Review show that its solve is out of date before the user presses Accept.
  /// Solve is available to replace the outdated result.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void reviewSaysItIsOutOfDateAsSoonAsTheDesignChanges(Theme theme) throws Exception {
    var live = open(theme, UnaryOperator.identity());
    var view = live.view();
    try {
      var source = live.source();
      openReviewForPadEdit(live, source);
      editWhileReviewIsOpen(view, source);
      ReviewScreenshotTest.shoot("solve-review-out-of-date", theme, view, WINDOW);

      // The banner's Solve runs what the run widget runs, once the module offers it again.
      awaitReviewSolve(view);
      ReviewScreenshotTest.shoot("solve-review-out-of-date-solve-ready", theme, view, WINDOW);
      var clicks = new AtomicInteger();
      ReviewScreenshotTest.shoot(
          "solve-review-out-of-date-reloading",
          theme,
          view,
          WINDOW,
          () -> checkReviewWhileGradeReloads(view, clicks));
      rerunReviewSolve(view, clicks);
    } finally {
      live.close();
    }
  }

  private static void openReviewForPadEdit(Live live, JTextComponent source) throws Exception {
    var view = live.view();
    SwingUtilities.invokeAndWait(() -> {
      int at = source.getText().indexOf("level = -60");
      assertTrue(at >= 0);
      source.select(at, at + "level = -60".length());
      source.replaceSelection("level = -61");
      view.reveal("bay.grade");
    });
    await(
        () -> live.engine().diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed()),
        () -> "The engine did not report the edit: " + live.engine().diagnostics());
    runWhenAvailable(view, SOLVE);
    SolvePreviewSteps.start(view);
    await(
        () -> edt(() -> view.proposals().isOpen() && !proposals(view.proposals()).busy()),
        () -> "The solve did not open Review: " + state(view));
    await(
        () -> edt(() -> view.unavailableReason(ProposalController.ACCEPT) == null),
        () -> "Accept never became available: " + state(view));
  }

  private static void editWhileReviewIsOpen(WorkspaceView view, JTextComponent source)
      throws Exception {
    assertFalse(edt(() -> outOfDateShown(view)));
    SwingUtilities.invokeAndWait(() -> {
      // The caret stays in grade, so the run widget keeps solving it.
      ((javax.swing.JTextArea) source).insert("# later\n", source.getDocument().getLength());
    });
    await(
        () -> edt(() -> outOfDateShown(view)),
        () ->
            "Review did not say it is out of date: "
                + edt(() -> texts(proposals(view.proposals()).pane().component())));
    SwingUtilities.invokeAndWait(() -> {
      for (int pass = 0; pass < 4; pass++) layout(view);
      assertTrue(view.proposals().isOpen(), "Review stays open to show what changed");
      assertEquals(OUT_OF_DATE, view.unavailableReason(ProposalController.ACCEPT));
      var accept =
          (JButton) named(proposals(view.proposals()).pane().component(), "reviewSolveAccept");
      BlockedButtons.assertInert(accept);
      var again =
          (JButton) named(proposals(view.proposals()).pane().component(), "reviewSolveAgain");
      assertNotNull(again);
      assertTrue(again.isShowing() || again.isVisible());
      assertEquals("Solve", again.getText());
    });
  }

  private static boolean reviewCanSolve(WorkspaceView view, JButton again) {
    return SOLVE.equals(again.getClientProperty("studio.actionId"))
        && Buttons.acts(again)
        && view.unavailableReason(SOLVE) == null;
  }

  private static void awaitReviewSolve(WorkspaceView view) throws Exception {
    await(
        () ->
            edt(() -> {
              var again =
                  (JButton)
                      named(proposals(view.proposals()).pane().component(), "reviewSolveAgain");
              return reviewCanSolve(view, again);
            }),
        () -> "Review's Solve did not become available: " + state(view));
  }

  private static void checkReviewWhileGradeReloads(WorkspaceView view, AtomicInteger clicks) {
    var again = (JButton) named(proposals(view.proposals()).pane().component(), "reviewSolveAgain");
    again.addActionListener(event -> clicks.incrementAndGet());
    view.selectElementForTest(null);
    var reason =
        (JTextComponent)
            named(proposals(view.proposals()).pane().component(), "reviewSolveAgainReason");
    assertEquals("Select an element to solve it.", reason.getText());
    view.selectElementForTest("bay.grade");
    BlockedButtons.assertInert(again);
    assertTrue(reason.isVisible(), "The reason for waiting must be visible");
    assertEquals("Loading bay.grade. Solve is offered when it has loaded.", reason.getText());
    assertEquals(again.getToolTipText(), reason.getText());
    assertEquals(again.getAccessibleContext().getAccessibleDescription(), reason.getText());
    var runSolve = (JButton) named(view, "workspaceSolve");
    assertFalse(runSolve.isEnabled());
    assertEquals(reason.getText(), runSolve.getToolTipText());
    assertEquals("Solve. " + reason.getText(), runSolve.getAccessibleContext().getAccessibleName());
    assertFalse(reason.getText().contains("Select an element to solve"));
    again.doClick(0);
    assertEquals(0, clicks.get(), "A disabled button does not dispatch a Solve");
  }

  private static void rerunReviewSolve(WorkspaceView view, AtomicInteger clicks) throws Exception {
    await(
        () ->
            edt(() -> {
              var again =
                  (JButton)
                      named(proposals(view.proposals()).pane().component(), "reviewSolveAgain");
              if (!reviewCanSolve(view, again)) return false;
              again.doClick(0);
              assertEquals(1, clicks.get(), "The enabled button must dispatch the click");
              return true;
            }),
        () -> "Review's Solve did not become available after reloading: " + state(view));
    SolvePreviewSteps.start(view);
    await(
        () ->
            edt(() ->
                view.proposals().isOpen()
                    && !proposals(view.proposals()).busy()
                    && view.unavailableReason(ProposalController.ACCEPT) == null
                    && !outOfDateShown(view)),
        () -> "Solving again did not replace the out-of-date result: " + state(view));
  }

  /// Solve keeps targeting the element the builder last selected, as a run configuration persists.
  /// With nothing ever selected in the window it offers grade, the one element that needs a solve;
  /// once grade was selected, the caret on a comment line leaves the run widget reading Solve
  /// grade, and pressing it selects grade in the Inspector and the preview, leaves the caret where
  /// it is and solves grade.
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
                      && solve.isEnabled()
                      && "solve.for-plan".equals(solve.getClientProperty("studio.actionId"))),
          () -> "Solve did not offer the needed element: " + edt(solve::getToolTipText));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertNull(view.selectedElementForTest());
        assertEquals("Solve bay.grade", solve.getText());
        assertEquals("Selects bay.grade and solves it.", solve.getToolTipText());
      });
      ReviewScreenshotTest.shoot("solve-no-element-selected", theme, view, WINDOW);

      SwingUtilities.invokeAndWait(() -> {
        live.window().grant(source);
        source.setCaretPosition(source.getText().indexOf("areas"));
      });
      await(
          () ->
              edt(() ->
                  "Solve bay.grade".equals(solve.getText())
                      && SOLVE.equals(solve.getClientProperty("studio.actionId"))),
          () -> "Solve bay.grade did not appear: " + edt(solve::getText));
      var placed = edt(() -> place(view, solve));
      SwingUtilities.invokeAndWait(() -> source.setCaretPosition(3));
      await(
          () ->
              edt(() ->
                  view.elementInspector().currentAddress() == null
                      && text(view.elementInspector()).contains("No element selected")),
          () -> "The Inspector did not empty: " + edt(() -> text(view.elementInspector())));
      SwingTestSignals.awaitState(
          () -> "solve.for-plan".equals(solve.getClientProperty("studio.actionId")),
          "Solve to target the last selected element");
      int caret = edt(source::getCaretPosition);
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertNull(view.selectedElementForTest());
        assertEquals("Solve bay.grade", solve.getText());
        assertTrue(solve.isEnabled());
        assertEquals("solve.for-plan", solve.getClientProperty("studio.actionId"));
        assertEquals("Selects bay.grade and solves it.", solve.getToolTipText());
        assertEquals(
            "Solve bay.grade. Selects bay.grade and solves it.",
            solve.getAccessibleContext().getAccessibleName());
        assertEquals(placed.getLocation(), place(view, solve).getLocation());
      });
      ReviewScreenshotTest.shoot("solve-last-selected-element", theme, view, WINDOW);

      clickSolveAndStart(view, solve, source, caret);
      await(
          () ->
              edt(() ->
                  view.elementInspector().currentAddress() != null
                      && "bay.grade"
                          .equals(InspectorTestHooks.shownElement(view.elementInspector()))),
          () -> "The Inspector did not show grade: " + edt(() -> text(view.elementInspector())));
      await(
          () -> edt(() -> view.proposals().isOpen() && !proposals(view.proposals()).busy()),
          () -> "Solve bay.grade did not solve grade: " + state(view));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("bay.grade", view.selectedElementForTest());
        assertEquals(caret, source.getCaretPosition(), "Solve leaves the caret where it is");
      });
      ReviewScreenshotTest.shoot("last-selected-element-solved", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> assertSolvePreviewReady(view));
    } finally {
      live.close();
    }
  }

  private static void clickSolveAndStart(
      WorkspaceView view, JButton solve, JTextComponent source, int caret) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      solve.doClick(0);
      assertEquals("bay.grade", view.selectedElementForTest());
      assertEquals("bay.grade", view.view3dPane().sliceView().selected());
      assertEquals(caret, source.getCaretPosition(), "Solve leaves the caret where it is");
    });
    SolvePreviewSteps.start(view);
  }

  private static void assertSolvePreviewReady(WorkspaceView view) {
    for (String name : List.of("solvePreviewBefore", "solvePreviewProposed")) {
      var choice =
          (javax.swing.JToggleButton) named(proposals(view.proposals()).pane().component(), name);
      assertTrue(choice.isEnabled());
      assertTrue(
          choice.getVisibleRect().width >= choice.getPreferredSize().width, choice.getText());
    }
    var message = (javax.swing.JLabel) named(view.statusBar(), "statusMessage");
    assertFalse(message.getText().contains("Opening the solve result"));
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
    var world = live.engine().world().orElseThrow();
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
        SiteMemory.prepare(states, new SiteScope(live.site(), world)).saved().window());
    var other = Files.createDirectories(temporary.resolve("other"));
    assertNull(SiteMemory.prepare(states, other).saved().window(), "The place is the site's own");

    var reopened =
        edt(() ->
            WorkspaceView.of(DemoSite.openWorld(world))
                .changeTheme(t -> {})
                .preferences(preferences)
                .build());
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
            + proposals(view.proposals()).busy()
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
