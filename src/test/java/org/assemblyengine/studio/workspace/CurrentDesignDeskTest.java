package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.StudioDeskTest.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.plan.PlanGenerationPanel;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

class CurrentDesignDeskTest {
  private static final String SOLVE = "Solve bay.grade first.";
  private static final Path GRADE = Path.of("bay/grade.ae");

  @Test
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void mountedCurrentDesignShowsThePendingSolveWhileHistoryKeepsTheSavedPlan(
      @TempDir Path temporary) throws Exception {
    var site = copyFixture(temporary);
    var preferences = preferences(site, temporary.resolve("settings"));
    var model = CellEditorWorkspaceTest.world(site);
    var view = open(model, preferences);
    try {
      awaitGrade(view, (LanguageServerSession) model.lsp());
      var previous = createPlan(view, model, CommandFlow.PLAN, "5");
      await("the staged plan to be current", () -> previous.equals(view.currentDesignPlan().id()));
      var current = createPlan(view, model, CommandFlow.STAGING, "8");
      assertNotEquals(previous, current);
      await(
          "the plan with the new stage limit to be current",
          () -> current.equals(view.currentDesignPlan().id()));
      mountOnCurrentDesign(view, previous);
      assertCurrentCard(view, current, previous);

      widenGrade(view);
      await(
          "the mounted card to show the solve while the current plan becomes stale",
          () ->
              SOLVE.equals(view.currentDesignPlan().text())
                  && !view.planOutOfDateSentence(current).isBlank());
      assertPendingSolve(view, current, previous);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
      WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
          .completion()
          .get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void demoCurrentDesignLeadsToRecordedHistory() throws Exception {
    var view = open(DemoSite.open(Path.of("demo/sites/neotrains-east").toAbsolutePath()), null);
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.run("view.plan");
        assertNull(find(view, JButton.class, CommandFlow.PLAN));
        assertNull(find(view, JButton.class, CommandFlow.STAGING));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void mountOnCurrentDesign(WorkspaceView view, String previous) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.selectStoredPlan(previous));
    await(
        "the previous plan to be selected",
        () -> previous.equals(view.planPane().selectedPlanId()));
    SwingUtilities.invokeAndWait(() -> {
      view.run("plan.show-in-preview");
      view.run("view.plan");
      view.setSize(960, 640);
      layout(view);
    });
    await(
        "the previous plan to be selected while the Current design card is mounted",
        () -> previous.equals(view.planPane().selectedPlanId()));
  }

  private static void assertCurrentCard(WorkspaceView view, String current, String previous)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(current, view.newestPlanId());
      assertEquals(ViewMode.SCENE, view.view3dPane().mode());
      assertTrue(view.previewData().isPlan(previous));
      assertEquals(PlanTestHooks.PLAN_IS_CURRENT, view.currentDesignPlan().text());
      // The pane says the plan on show is not the current one and offers the way to it.
      assertTrue(find(view.planPane(), Prose.class, "planLeadEarlier").isVisible());
      assertTrue(find(view.planPane(), JButton.class, "planLeadShowCurrent").isVisible());
      assertNull(view.unavailableReason(CommandFlow.STAGING));
      assertNull(find(view, JButton.class, CommandFlow.PLAN));
    });
    screenshot(view, "current");
  }

  private static void widenGrade(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(GRADE, 1, 1));
    await("the grade design file", () -> GRADE.equals(view.editorPanel().currentFile()));
    SwingUtilities.invokeAndWait(() -> {
      var editor = find(view.editorPanel(), JTextArea.class, null);
      assertTrue(editor.isEditable());
      var original = editor.getText();
      var wider = original.replace("max = [10, -56, 10]", "max = [11, -56, 10]");
      assertNotEquals(original, wider);
      editor.setText(wider);
      view.run("file.save");
    });
  }

  private static void assertPendingSolve(WorkspaceView view, String current, String previous)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(SOLVE, view.currentDesignPlan().text());
      assertNull(view.currentDesignPlan().id());
      assertFalse(view.toolbarCommands().contains(CommandFlow.APPLY));
      assertNull(find(view, JButton.class, CommandFlow.PLAN));
      assertNotNull(view.unavailableReason(CommandFlow.STAGING));
      assertNotEquals(SOLVE, view.planOutOfDateSentence(current));
      assertEquals(previous, view.planPane().selectedPlanId());
    });
    screenshot(view, "pending-solve");
  }

  private static WorkspaceView open(DemoSite model, StudioPreferences preferences)
      throws Exception {
    var open =
        new FutureTask<>(() -> {
          StudioTheme.install(Theme.LIGHT);
          var original = WorkspaceView.hostFactory;
          StudioDesk.install();
          try {
            return WorkspaceView.of(model).onQuit(() -> {}).preferences(preferences).build();
          } finally {
            WorkspaceView.hostFactory = original;
          }
        });
    SwingUtilities.invokeAndWait(open);
    return open.get();
  }

  private static void awaitGrade(WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    await(
        "the engine to check grade with the saved inputs",
        () ->
            !view.loading()
                && view.hasPlanInputs()
                && !engine.checkingDesign()
                && engine.elements().stream()
                    .anyMatch(element -> "bay.grade".equals(element.name()))
                && view.primaryCommand(CommandFlow.PLAN));
  }

  private static String createPlan(WorkspaceView view, DemoSite model, String action, String stage)
      throws Exception {
    var site = model.root();
    var opened = new LinkedBlockingQueue<PlanGenerationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.unavailableReason(action));
      view.configurePlanPanel(path -> {
        var panel =
            org.assemblyengine.studio.workspace.plan.WorldPlanComparison.panel(
                new org.assemblyengine.studio.workspace.site.SiteScope(model));
        opened.add(panel);
        return panel;
      });
      view.run(action);
    });
    var panel = opened.poll(15, TimeUnit.SECONDS);
    assertNotNull(panel, action);
    int previous = view.commandRuns().history(site, "planGeneration").size();
    try {
      SwingUtilities.invokeAndWait(() -> {
        find(panel, JTextField.class, "planGenerationStage").setText(stage);
        var create = find(panel, JButton.class, "planGenerationRun");
        assertTrue(Buttons.acts(create));
        create.doClick(0);
      });
      await("Create plan to finish", () -> completed(view, site, previous));
      var entry = view.commandRuns().history(site, "planGeneration").getLast();
      assertTrue(entry.succeeded(), entry.report()::summary);
      assertNotNull(entry.planConfirmation(), entry.report()::summary);
      return entry.planConfirmation().planId();
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static boolean completed(WorkspaceView view, Path site, int previous) {
    var history = view.commandRuns().history(site, "planGeneration");
    return history.size() > previous && !history.getLast().running();
  }

  private static Path copyFixture(Path temporary) throws IOException {
    var source = Path.of(System.getenv("STUDIO_NEXT_EARTHWORKS"));
    var site = temporary.resolve("site");
    try (var paths = Files.walk(source)) {
      for (var path : paths.toList()) {
        var relative = source.relativize(path);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    return site.toRealPath();
  }

  private static StudioPreferences preferences(Path site, Path settings) throws IOException {
    var lock = Json.object(Json.read(site.resolve("ae.lock")));
    var component = (String) Json.object(lock.get("components")).get("earthworks");
    var consent = Files.createDirectories(settings.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(component.substring("sha256:".length()) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(settings.resolve("preferences.properties"));
    preferences.setEnginePath(Path.of(System.getenv("AE_TEST_RUNTIME"), "ae").toAbsolutePath());
    preferences.setSiteTrust(site, true);
    return preferences;
  }

  private static void await(String description, BooleanSupplier ready) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
    do {
      var check = new FutureTask<>(ready::getAsBoolean);
      SwingUtilities.invokeAndWait(check);
      if (check.get()) return;
      Thread.sleep(25);
    } while (System.nanoTime() < deadline);
    throw new AssertionError("Timed out waiting for " + description);
  }

  private static void screenshot(WorkspaceView view, String state) throws Exception {
    var output = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
    for (var theme : Theme.values()) {
      var capture =
          new FutureTask<>(() -> {
            StudioTheme.switchTo(theme);
            StudioTheme.refreshTree(view);
            layout(view);
            var image =
                new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try {
              view.printAll(graphics);
            } finally {
              graphics.dispose();
            }
            return image;
          });
      SwingUtilities.invokeAndWait(capture);
      ImageIO.write(
          capture.get(),
          "png",
          output.resolve("plan-home-" + state + "-" + theme.id() + ".png").toFile());
    }
  }

  private static void layout(Container component) {
    component.doLayout();
    for (var child : component.getComponents())
      if (child.isVisible() && child instanceof Container nested) layout(nested);
  }
}
