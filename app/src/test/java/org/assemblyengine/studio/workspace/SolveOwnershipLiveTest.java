package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.currentEditor;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SolveOwnershipLiveTest {
  private static final Path PIERS = Path.of("piers.ae");
  private static final String PIER = "pier_0034";
  private static final String SPRUCE = "\"minecraft:spruce_planks\"";
  private static final String GRADE_ACTION = "extension.earthworks.action.solve";
  private static final Duration WAIT = Duration.ofSeconds(20);

  @TempDir Path temporary;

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
        site.resolve(PIERS),
        """
        cells pier_0034 {
          box = { min = [24, 64, 99] max = [24, 69, 99] }
          block = "minecraft:spruce_planks"
        }
        """);
    var model = DemoSite.openLocal(site);
    var preferences = EarthworksSite.preferences(temporary.resolve("state"), site, null, engine);
    var view =
        onEdt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model, path -> {}, ignored -> {}, null, preferences);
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
    var marker = Path.of("marker.ae");
    Files.writeString(
        fixture.site().resolve(marker),
        """
        cells marker {
          box = { min = [1, -60, 1] max = [1, -60, 1] }
          block = "minecraft:stone"
        }
        """);
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(theme, model);
    try {
      fixture.selectStoredInputs(engine);
      openElement(view, engine, EarthworksWorkspaceFixture.DESIGN, "grade");
      awaitGradeSolve(view);
      SwingUtilities.invokeAndWait(() -> assertSolvePublicationRetiresWithItsAction(view));
      openElement(view, engine, marker, "marker");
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
    assertEquals(EarthworksWorkspaceFixture.DESIGN.toString(), binding.declaration().path());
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
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    installOtherModule(fixture.site());
    var model = DemoSite.openLocal(fixture.site());
    var view = fixture.open(Theme.LIGHT, model);
    var engine = (LanguageServerSession) model.lsp();
    try {
      fixture.selectStoredInputs(engine);
      openElement(view, engine, EarthworksWorkspaceFixture.DESIGN, "grade");
      awaitGradeSolve(view);
      assertReportsCannotRetargetGrade(view);
      replace(view, "replant = none", "replant = \"none");
      awaitSource(view, engine, "grade", true);
      var reason = "Fix the error in grade.ae to solve";
      awaitState(() -> reason.equals(solve(view).getToolTipText()), reason, 20);
      onEdt(() -> {
        var solve = solve(view);
        assertEquals("Solve grade", solve.getText());
        assertEquals(reason, solve.getAccessibleContext().getAccessibleName());
        assertFalse(solve.isEnabled());
        assertNull(solve.getClientProperty("studio.actionId"));
        return null;
      });
      replace(view, "replant = \"none", "replant = none");
      awaitSource(view, engine, "grade", false);
      awaitGradeSolve(view);
      SwingUtilities.invokeAndWait(() -> view.reveal("berm"));
      var owner = "Select grade for berm’s solve controls.";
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
    Files.copy(testSite.resolve(jar), site.resolve(jar));
    var lockFile = site.resolve("ae.lock");
    var lock = Json.object(Json.read(lockFile));
    Json.object(lock.get("components")).put("fixture.test", pin);
    Files.writeString(lockFile, Json.encode(lock));
    var siteFile = site.resolve("site.ae");
    var design = Files.readString(siteFile);
    Files.writeString(
        siteFile,
        design.replace("uses = [\"earthworks\"]", "uses = [\"earthworks\", \"fixture.test\"]"));
    ExtensionUiFixture.rememberConsent(site, temporary.resolve("state"));
  }

  private static void assertReportsCannotRetargetGrade(WorkspaceView view) throws Exception {
    onEdt(() -> {
      var earthworks = context(view, "earthworks");
      var other = context(view, "fixture.test");
      var grade = earthworks.solveStatus();
      earthworks.publishSolveStatus(Optional.of(report("berm", "solve")));
      other.publishSolveStatus(Optional.of(report("grade", "greet")));
      other.refreshActionAvailability();
      assertEquals("grade", view.elementInspector().shownElement());
      assertEquals("Solve grade", solve(view).getText());
      assertEquals(
          "Needs solve. The extension doesn't offer Solve in Studio for grade.",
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
    awaitState(() -> !view.solveElementLoading(), "members for " + name, 20);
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
        () -> selected.equals(view.elementInspector().shownElement()) && showsError(view) == broken,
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
