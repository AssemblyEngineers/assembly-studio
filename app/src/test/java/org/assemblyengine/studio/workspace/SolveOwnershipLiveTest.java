package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.currentEditor;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicPopupMenuUI;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SolveOwnershipLiveTest {
  private static final Path PIERS = Path.of("bay/piers.ae");
  private static final String PIER = "bay.pier_0034";
  private static final String SPRUCE = "\"minecraft:spruce_planks\"";
  private static final String GRADE_ACTION = "extension.earthworks.action.solve";
  private static final String GRADE_UNDO = "extension.earthworks.action.undo-grade";
  private static final String HISTORY_UNDO = "edit.undo-workspace-edit";
  private static final Duration WAIT = Duration.ofSeconds(20);

  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void keyboardSolveOptionsUndoThePublishedResultWithAnUnrelatedTopEdit(Theme theme)
      throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    Files.writeString(FixtureSite.inAssembly(fixture.site(), "notes.ae"), "# before\n");
    var model = fixture.world();
    var unrelated = fixture.site().resolve("bay/notes.ae");
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(theme, model);
    try {
      fixture.selectWorldInputs(engine);
      openElement(view, engine, EarthworksWorkspaceFixture.WORLD_DESIGN, "bay.grade");
      awaitGradeSolve(view);
      long sources = engine.designSourceRevision();
      DesignEditUndoTest.apply(view, unrelated, "# before", "# after");
      DesignEditUndoTest.awaitAction(view, "edit.undo-workspace-edit");
      // Studio tells the engine of the closed notes.ae as the edit completes, and the check that
      // starts withdraws the solve options until it ends. Wait for that check here, so the menu
      // opens on its result.
      assertTrue(engine.designSourceRevision() > sources, "the engine heard of notes.ae");
      awaitState(engine::designCurrent, "the engine to check notes.ae", 10);
      openElement(view, engine, EarthworksWorkspaceFixture.WORLD_DESIGN, "bay.grade");
      awaitGradeSolve(view);
      awaitGradeSurface(view);
      assertPublishedUndo(view, theme);
      assertEquals("# after\n", Files.readString(unrelated));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertPublishedUndo(WorkspaceView view, Theme theme) throws Exception {
    var runs = new AtomicInteger();
    onEdt(() -> {
      context(view, "earthworks").action(gradeUndo(Optional::empty, runs::incrementAndGet));
      return null;
    });
    var image =
        whenUndoIsOffered(
            view,
            () -> {
              assertEquals("Undo Edit design", view.actionName(Actions.get(HISTORY_UNDO)));
              var popup = keyboardSolveOptions(view);
              assertEquals("Undo grade result (earthworks)", enabledGradeUndo(popup).getText());
              return ReviewScreenshotTest.capture(popup, popup.getPreferredSize(), () -> {});
            });
    ReviewScreenshotTest.writeCapture("solve-options", theme, image);
    // A design check that starts after the menu opens closes it, because the engine cannot confirm
    // the declaration until the check ends. Earthworks also publishes its own solve status each
    // time a read of the selection ends, which replaces the published undo and closes the menu,
    // and the reads that the edit started can end in a burst. Open it again, as a person would,
    // until the reads have settled.
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (System.nanoTime() < deadline) {
      var popup = whenUndoIsOffered(view, () -> openPublishedUndo(view));
      if (onEdt(() -> popup.isVisible() && chooseGradeUndo(popup, runs))) return;
    }
    fail("Solve options closed before a choice for " + WAIT.toSeconds() + " seconds");
  }

  /// Runs `then` in the event that first finds the published undo among the solve options. While a
  /// design check runs the engine cannot confirm the declaration and Studio offers no options, so
  /// the report is published again until the options are there, and `then` opens the menu in that
  /// same event, before another check can start.
  private static <T> T whenUndoIsOffered(WorkspaceView view, Callable<T> then) throws Exception {
    var result = new AtomicReference<T>();
    awaitState(
        () -> {
          publishUndo(context(view, "earthworks"), "undo-grade");
          if (view.unavailableReason("solve.options") != null) return false;
          try {
            result.set(then.call());
          } catch (RuntimeException | Error failure) {
            throw failure;
          } catch (Exception failure) {
            throw new IllegalStateException(failure);
          }
          return true;
        },
        "Solve options that offer the published undo",
        20);
    return result.get();
  }

  /// Chooses the item as the keyboard does, in a later event than the one that opened the menu.
  private static boolean chooseGradeUndo(JPopupMenu popup, AtomicInteger runs) {
    var item = enabledGradeUndo(popup);
    MenuSelectionManager.defaultManager().setSelectedPath(new MenuElement[] {popup, item});
    var activate = item.getActionMap().get("doClick");
    assertNotNull(activate);
    activate.actionPerformed(
        new ActionEvent(item, ActionEvent.ACTION_PERFORMED, item.getActionCommand()));
    assertFalse(popup.isVisible());
    // A design check can replace the offered options after the menu opened and before the menu
    // closes for it. The choice then refuses, which is the same expiry seen one event early.
    if (runs.get() == 0) return false;
    assertEquals(1, runs.get());
    item.doClick(0);
    assertEquals(1, runs.get());
    return true;
  }

  @Test
  void anOpenSolvePopupExpiresOnRegistrationSelectionOrConnectionChanges() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = fixture.world();
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.LIGHT, model);
    try {
      fixture.selectWorldInputs(engine);
      openElement(view, engine, EarthworksWorkspaceFixture.WORLD_DESIGN, "bay.grade");
      awaitGradeSolve(view);
      awaitGradeSurface(view);
      var runs = new AtomicInteger();
      var published =
          onEdt(() -> {
            assertReplacementDoesNotRun(view, runs);
            var popup = openPublishedUndo(view);
            enabledGradeUndo(popup);
            return popup;
          });
      SwingUtilities.invokeAndWait(() -> {
        assertReportReplacementClosesPopup(view, published, runs);
        var popup = openPublishedUndo(view);
        var stale = enabledGradeUndo(popup);
        view.reveal("bay.berm");
        assertEquals("bay.berm", InspectorTestHooks.shownElement(view.elementInspector()));
        assertExpired(popup, stale, runs);
      });
      openElement(view, engine, EarthworksWorkspaceFixture.WORLD_DESIGN, "bay.grade");
      awaitGradeSolve(view);
      SwingUtilities.invokeAndWait(() -> {
        var popup = openPublishedUndo(view);
        var stale = enabledGradeUndo(popup);
        engine.disconnect();
        assertExpired(popup, stale, runs);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertReplacementDoesNotRun(WorkspaceView view, AtomicInteger runs) {
    var earthworks = context(view, "earthworks");
    var undo = gradeUndo(Optional::empty, runs::incrementAndGet);
    var registration = earthworks.action(undo);
    var popup = openPublishedUndo(view);
    var stale = enabledGradeUndo(popup);
    registration.close();
    assertFalse(popup.isVisible());
    assertNotNull(view.unavailableReason("solve.options"));
    var disabled = new AtomicBoolean(true);
    earthworks.action(
        gradeUndo(
            () -> disabled.get() ? Optional.of("This result is still in use.") : Optional.empty(),
            runs::incrementAndGet));
    publishUndo(earthworks, undo.id());
    var replacement = onlyOption(keyboardSolveOptions(view), GRADE_UNDO);
    assertFalse(replacement.isEnabled());
    assertEquals("This result is still in use.", replacement.getToolTipText());
    disabled.set(false);
    earthworks.refreshActionAvailability();
    assertExpired(popup, stale, runs);
  }

  private static void assertReportReplacementClosesPopup(
      WorkspaceView view, JPopupMenu popup, AtomicInteger runs) {
    assertTrue(popup.isVisible());
    var stale = enabledGradeUndo(popup);
    // The module can publish again while the same declaration and registration are still live.
    publishWithoutUndo(view);
    assertExpired(popup, stale, runs);
    onlyOption(keyboardSolveOptions(view), HISTORY_UNDO);
  }

  private static JPopupMenu openPublishedUndo(WorkspaceView view) {
    // The live module also publishes from background completions. Open against this report in
    // the same EDT turn so a queued module update cannot change which command the test captures.
    publishUndo(context(view, "earthworks"), "undo-grade");
    var popup = keyboardSolveOptions(view);
    showWithoutScreen(view, popup);
    return popup;
  }

  private static void showWithoutScreen(WorkspaceView view, JPopupMenu popup) {
    // Use Swing's popup lifecycle. FlatLaf needs a display to place the menu.
    popup.setUI(new BasicPopupMenuUI());
    popup.setInvoker(view.workspaceToolbar());
    popup.setVisible(true);
    assertTrue(popup.isVisible());
  }

  private static JMenuItem enabledGradeUndo(JPopupMenu popup) {
    var undo = onlyOption(popup, GRADE_UNDO);
    assertTrue(Buttons.acts(undo));
    return undo;
  }

  private static void assertExpired(JPopupMenu popup, JMenuItem stale, AtomicInteger runs) {
    assertFalse(popup.isVisible());
    stale.doClick(0);
    assertEquals(0, runs.get());
  }

  @Test
  void workspaceUndoFallbackCannotReplayANewerStepWithTheSameName() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    Files.writeString(FixtureSite.inAssembly(fixture.site(), "notes.ae"), "# before\n");
    var model = fixture.world();
    var unrelated = fixture.site().resolve("bay/notes.ae");
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.LIGHT, model);
    try {
      fixture.selectWorldInputs(engine);
      DesignEditUndoTest.apply(view, unrelated, "# before", "# first");
      DesignEditUndoTest.awaitAction(view, HISTORY_UNDO);
      openElement(view, engine, EarthworksWorkspaceFixture.WORLD_DESIGN, "bay.grade");
      awaitGradeSolve(view);
      var stale =
          onEdt(() -> {
            var fallback = workspaceUndo(view);
            assertTrue(Buttons.acts(fallback));
            assertEquals("Undo Edit design", fallback.getText());
            return fallback;
          });
      DesignEditUndoTest.apply(view, unrelated, "# first", "# second");
      DesignEditUndoTest.awaitAction(view, HISTORY_UNDO);
      // The edit starts a check at once, which withdraws the solve options until it ends.
      awaitState(engine::designCurrent, "the engine to check notes.ae", 10);
      awaitGradeSolve(view);
      SwingUtilities.invokeAndWait(() -> {
        stale.doClick(0);
        assertNull(view.unavailableReason(HISTORY_UNDO));
        assertEquals("Undo Edit design", view.actionName(Actions.get(HISTORY_UNDO)));
      });
      assertEquals("# second\n", Files.readString(unrelated));
      SwingUtilities.invokeAndWait(() -> workspaceUndo(view).doClick(0));
      DesignEditUndoTest.awaitText(unrelated, "# first\n");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static JMenuItem workspaceUndo(WorkspaceView view) {
    publishWithoutUndo(view);
    return onlyOption(keyboardSolveOptions(view), HISTORY_UNDO);
  }

  private static void publishWithoutUndo(WorkspaceView view) {
    var earthworks = context(view, "earthworks");
    earthworks.publishSolveStatus(Optional.of(report("grade", "solve")));
    earthworks.refreshActionAvailability();
  }

  private static Contributions.Action gradeUndo(
      Supplier<Optional<String>> unavailable, Runnable run) {
    return new Contributions.Action(
        "undo-grade",
        "Undo grade result",
        "Restore the previous grade result.",
        Optional.empty(),
        Optional.empty(),
        unavailable,
        run);
  }

  private static void publishUndo(ModuleContext context, String action) {
    context.publishSolveStatus(
        Optional.of(
            new SolveStatus(
                "grade",
                Contributions.SolveStanding.SOLVED,
                Optional.empty(),
                Optional.empty(),
                Optional.of(action))));
    context.refreshActionAvailability();
  }

  private static JMenuItem onlyOption(JPopupMenu popup, String id) {
    assertEquals(1, popup.getComponentCount(), () -> "Expected only " + id + " in Solve options");
    var item = assertInstanceOf(JMenuItem.class, popup.getComponent(0));
    assertEquals(id, item.getClientProperty("studio.actionId"));
    return item;
  }

  static JPopupMenu keyboardSolveOptions(WorkspaceView view) {
    var toolbar = view.workspaceToolbar();
    var shown = new AtomicReference<JPopupMenu>();
    toolbar.solvePopupDisplayForTest(shown::set);
    assertNull(view.unavailableReason("solve.options"));
    CommandPaletteTest.chooseWithoutShortcut(view, "solve.options");
    return assertInstanceOf(JPopupMenu.class, shown.get());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aCellsDeclarationHasNoSolveBeforeDuringOrAfterAQuoteError(Theme theme) throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine));
    var site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    Files.writeString(
        site.resolve("site.ae"),
        """
        site rail_yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 60, 0] max = [127, 80, 127] }
          uses = []
        }
        """);
    Files.writeString(
        site.resolve("piers.ae"),
        """
        cells pier_0034 {
          box = { min = [24, 64, 99] max = [24, 69, 99] }
          block = "minecraft:spruce_planks"
        }
        """);
    var model =
        DemoSite.openWorld(
            WorldServeFixture.scope(engine, WorldServeFixture.convert(engine, site)).inspection());
    var preferences = EarthworksSite.preferences(temporary.resolve("state"), site, null, engine);
    var view =
        onEdt(() -> {
          StudioTheme.install(theme);
          return WorkspaceView.of(model)
              .changeTheme(ignored -> {})
              .preferences(preferences)
              .build();
        });
    try {
      openElement(view, model.lsp(), PIERS, PIER);
      assertNoSolve(view);
      var unclosed = SPRUCE.substring(0, SPRUCE.length() - 1);
      replace(view, SPRUCE, unclosed);
      awaitSource(view, model.lsp(), PIER, true);
      assertNoSolve(view);
      assertTrue(
          model.lsp().diagnostics().stream()
              .anyMatch(finding -> PIERS.toString().equals(finding.file()) && finding.line() == 2));
      SwingUtilities.invokeAndWait(() -> view.run("view.findings"));
      ReviewScreenshotTest.shoot(
          "cells-source-error-without-solve", theme, view, new Dimension(1440, 900));
      replace(view, unclosed, SPRUCE);
      awaitSource(view, model.lsp(), PIER, false);
      assertNoSolve(view);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void selectingCellsInAnEarthworksSiteHidesTheLastSolve(Theme theme) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var marker = Path.of("bay/marker.ae");
    Files.writeString(
        FixtureSite.inAssembly(fixture.site(), "marker.ae"),
        """
        cells marker {
          box = { min = [1, -60, 1] max = [1, -60, 1] }
          block = "minecraft:stone"
        }
        """);
    var model = fixture.world();
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(theme, model);
    try {
      fixture.selectWorldInputs(engine);
      openElement(view, engine, EarthworksWorkspaceFixture.WORLD_DESIGN, "bay.grade");
      awaitGradeSolve(view);
      SwingUtilities.invokeAndWait(() -> assertSolvePublicationRetiresWithItsAction(view));
      openElement(view, engine, marker, "bay.marker");
      assertNoSolve(view);
      SwingUtilities.invokeAndWait(() -> {
        var earthworks = context(view, "earthworks");
        earthworks.publishSolveStatus(Optional.of(report("grade", "solve")));
        assertTrue(earthworks.solveBinding().isEmpty());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertSolvePublicationRetiresWithItsAction(WorkspaceView view) {
    var earthworks = context(view, "earthworks");
    var grade = earthworks.solveStatus();
    var action =
        new Contributions.Action(
            "temporary-solve",
            "Solve grade",
            "Solve grade",
            Optional.empty(),
            Optional.empty(),
            Optional::empty,
            () -> {});
    var registration = earthworks.action(action);
    earthworks.publishSolveStatus(Optional.of(report("grade", action.id())));
    var binding = earthworks.solveBinding().orElseThrow();
    assertEquals(EarthworksWorkspaceFixture.WORLD_DESIGN.toString(), binding.declaration().path());
    registration.close();
    var replacement = earthworks.action(action);
    try {
      assertTrue(earthworks.solveBinding().isEmpty());
    } finally {
      replacement.close();
      earthworks.publishSolveStatus(grade);
      earthworks.refreshActionAvailability();
    }
  }

  @Test
  void anEarthworkKeepsItsRepairReasonAndTheLandformKeepsItsSolveOwner() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copySite(temporary);
    WorldServeFixture.convert(fixture.executable(), fixture.site());
    installOtherModule(fixture.site());
    var model = fixture.world();
    var view = fixture.open(Theme.LIGHT, model);
    var engine = (LanguageServerSession) model.lsp();
    try {
      fixture.selectWorldInputs(engine);
      openElement(view, engine, EarthworksWorkspaceFixture.WORLD_DESIGN, "bay.grade");
      awaitGradeSolve(view);
      assertReportsCannotRetargetGrade(view);
      replace(view, "replant = none", "replant = \"none");
      awaitSource(view, engine, "bay.grade", true);
      var reason = "Fix the error in grade.ae to solve";
      awaitState(() -> reason.equals(solve(view).getToolTipText()), reason, 20);
      onEdt(() -> {
        var solve = solve(view);
        assertEquals("Solve bay.grade", solve.getText());
        assertEquals(reason, solve.getAccessibleContext().getAccessibleName());
        assertFalse(solve.isEnabled());
        assertNull(solve.getClientProperty("studio.actionId"));
        return null;
      });
      replace(view, "replant = \"none", "replant = none");
      awaitSource(view, engine, "bay.grade", false);
      awaitGradeSolve(view);
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.berm"));
      var owner = "Select bay.grade for bay.berm’s solve controls.";
      awaitState(() -> owner.equals(solve(view).getToolTipText()), owner, 20);
      onEdt(() -> {
        var earthworks = context(view, "earthworks");
        earthworks.publishSolveStatus(Optional.of(report("berm", "solve")));
        earthworks.refreshActionAvailability();
        assertEquals("Solve", solve(view).getText());
        assertEquals(owner, solve(view).getToolTipText());
        assertFalse(solve(view).isEnabled());
        assertNull(solve(view).getClientProperty("studio.actionId"));
        assertNull(view.unavailableReason("scene.go-to-solving-element"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private void installOtherModule(Path site) throws Exception {
    var testSite = ExtensionUiFixture.copySite(temporary.resolve("test-extension"));
    var fixtureLock = Json.object(Json.read(testSite.resolve("ae.lock")));
    var pin = (String) Json.object(fixtureLock.get("components")).get("fixture.test");
    var jar = Path.of(".ae/components", pin.substring("sha256:".length()) + ".jar");
    Files.copy(
        testSite.resolve(jar), site.resolve(".ae-world/components").resolve(jar.getFileName()));
    var lockFile = site.resolve("world.lock");
    var lock = Json.object(Json.read(lockFile));
    Json.object(lock.get("components")).put("fixture.test", pin);
    Files.writeString(lockFile, Json.encode(lock));
    var siteFile = site.resolve("world.ae");
    var design = Files.readString(siteFile);
    Files.writeString(
        siteFile,
        design.replace("uses = [\"earthworks\"]", "uses = [\"earthworks\", \"fixture.test\"]"));
    ExtensionUiFixture.rememberConsent(testSite, temporary.resolve("state"));
  }

  private static void assertReportsCannotRetargetGrade(WorkspaceView view) throws Exception {
    onEdt(() -> {
      var earthworks = context(view, "earthworks");
      var other = context(view, "fixture.test");
      var grade = earthworks.solveStatus();
      earthworks.publishSolveStatus(Optional.of(report("berm", "solve")));
      other.publishSolveStatus(Optional.of(report("grade", "greet")));
      other.refreshActionAvailability();
      assertEquals("bay.grade", InspectorTestHooks.shownElement(view.elementInspector()));
      assertEquals("Solve bay.grade", solve(view).getText());
      assertEquals(
          "Needs solve. The extension doesn’t offer Solve in Studio for bay.grade.",
          solve(view).getToolTipText());
      assertFalse(solve(view).isEnabled());
      assertNull(solve(view).getClientProperty("studio.actionId"));
      earthworks.publishSolveStatus(grade);
      earthworks.refreshActionAvailability();
      assertEquals(GRADE_ACTION, solve(view).getClientProperty("studio.actionId"));
      other.publishSolveStatus(Optional.empty());
      return null;
    });
  }

  private static ModuleContext context(WorkspaceView view, String component) {
    return view.extensionSession().loadedModules().stream()
        .filter(module -> component.equals(module.name()))
        .findFirst()
        .orElseThrow()
        .context();
  }

  private static SolveStatus report(String element, String action) {
    return new SolveStatus(
        element,
        Contributions.SolveStanding.NEEDS_SOLVE,
        Optional.of(action),
        Optional.empty(),
        Optional.empty());
  }

  private static void openElement(WorkspaceView view, LanguageServer engine, Path file, String name)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    EngineWaits.await(
        engine,
        () -> engine.elements().stream().anyMatch(element -> name.equals(element.name())),
        WAIT,
        () -> "The engine did not publish " + name + ": " + engine.diagnostics());
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().open(file);
      view.reveal(name);
    });
    awaitSource(view, engine, name, false);
    awaitState(() -> !view.extensionHost().solveElementLoading(), "members for " + name, 20);
  }

  private static void replace(WorkspaceView view, String from, String to) throws Exception {
    onEdt(() -> {
      var editor = currentEditor(view.editorPanel());
      var start = editor.getText().indexOf(from);
      assertTrue(start >= 0, from);
      editor.replaceRange(to, start, start + from.length());
      editor.setCaretPosition(start + to.length());
      return null;
    });
  }

  private static void awaitSource(
      WorkspaceView view, LanguageServer engine, String selected, boolean broken) throws Exception {
    EngineWaits.await(
        engine,
        () ->
            !engine.checkingDesign()
                && engine.diagnostics().stream().anyMatch(SolveStanding::designError) == broken,
        WAIT,
        () -> "Design check did not settle: " + engine.diagnostics());
    awaitState(
        () ->
            selected.equals(InspectorTestHooks.shownElement(view.elementInspector()))
                && showsError(view) == broken,
        "selection and findings for " + selected,
        20);
  }

  private static boolean showsError(WorkspaceView view) {
    return named(view, "findingCounts") instanceof JLabel findings
        && findings.getText().contains("error");
  }

  private static void awaitGradeSolve(WorkspaceView view) throws Exception {
    awaitState(
        () ->
            GRADE_ACTION.equals(solve(view).getClientProperty("studio.actionId"))
                && solve(view).isEnabled(),
        "the Earthworks solve action",
        20);
  }

  private static void awaitGradeSurface(WorkspaceView view) throws Exception {
    // The Solve button can enable before the module finishes loading and reporting its saved
    // surface. The Section action needs the loaded surface.
    awaitState(
        () -> view.unavailableReason("extension.earthworks.action.section") == null,
        "the saved grade surface",
        20);
  }

  private static void assertNoSolve(WorkspaceView view) throws Exception {
    onEdt(() -> {
      var solve = solve(view);
      assertFalse(solve.getParent().isVisible(), solve.getText() + " / " + solve.getToolTipText());
      assertNull(solve.getClientProperty("studio.actionId"));
      return null;
    });
  }

  private static JButton solve(WorkspaceView view) {
    return assertInstanceOf(JButton.class, named(view, "workspaceSolve"));
  }
}
