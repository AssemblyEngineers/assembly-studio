package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PlanStagingWorkspaceTest {
  private static final String SINGLE = "p-49bcd844612d72ac";
  private static final String STAGED = "p-e97e74ba688be2ce";
  private static final String LIMIT = "100";
  private static final Path FIXTURES = Path.of("src/test/resources/contracts/plan-directory");
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void createsBothVariationsFromTheSameSavedInputsAndOpensTheMatchAfterReopen(Theme theme)
      throws Exception {
    var site = Site.create(temporary);
    var view = site.open(theme);
    try {
      site.create(view, CommandFlow.PLAN, "", "", SINGLE);
      awaitCurrent(view, SINGLE);
      assertEquals(
          PlanFreshness.PLAN_IS_CURRENT, onEdt(() -> view.unavailableReason("plan.repeat")));
      site.create(view, CommandFlow.STAGING, "", LIMIT, STAGED);
      awaitCurrent(view, STAGED);
      assertEquals(
          new PlanInspection.Staging(3, 100),
          PlanInspection.inspect(site.root(), STAGED).manifest().staging().orElseThrow());
      site.clearStagingFromSummary(view, theme);
      awaitCurrent(view, SINGLE);
      assertTrue(PlanInspection.inspect(site.root(), SINGLE).manifest().staging().isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    site.assertReuseAfterReopen(theme);
  }

  @Test
  void aCompletedRunWithUnconfirmedDesignBytesStillAllowsChangingTheLimit() throws Exception {
    var site = Site.create(temporary);
    site.write(STAGED);
    var manifest = PlanDesignInputs.read(site.root(), STAGED);
    var uncertain =
        new SiteState.Planned(
            STAGED,
            null,
            System.currentTimeMillis(),
            site.snapshot(),
            site.registry(),
            manifest.manifestFingerprint());
    SiteStateStore.open(site.preferences().siteStatesDirectory(), site.root())
        .save(SiteState.empty().withPlanned(uncertain));
    var view = site.open(Theme.LIGHT);
    try {
      assertEquals(
          PlanDesignMatch.UNCONFIRMED, onEdt(() -> view.planFreshness().facts().design(STAGED)));
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      try {
        onEdt(() -> {
          assertEquals(LIMIT, limit(panel).getText());
          assertTrue(button(panel, "Run").isEnabled(), "Unconfirmed inputs need a command review.");
          assertNull(named(panel, "planGenerationOpenSaved"));
          return null;
        });
        site.submit(view, panel, "", SINGLE);
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
      awaitCurrent(view, SINGLE);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aChangedCompanionIsNeverOpenedAsTheMatchingPlan() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.create(view, CommandFlow.PLAN, "", LIMIT, STAGED);
      awaitCurrent(view, STAGED);
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      try {
        Files.writeString(site.root().resolve(".ae/plans/" + STAGED + "/stages.json"), "{}");
        onEdt(() -> {
          button(panel, "OpenSaved").doClick(0);
          return null;
        });
        awaitState(() -> result(panel).contains(PlanOptions.CHANGED), "the changed-plan refusal");
        assertTrue(site.runs().isEmpty(), "Opening a matching plan must never launch ae.");
        assertFalse(onEdt(panel::dismissed));
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void awaitCurrent(WorkspaceView view, String plan) throws Exception {
    awaitState(
        () ->
            plan.equals(view.currentDesignPlan().id())
                && view.planFreshness().facts().design(plan) == PlanDesignMatch.CONFIRMED,
        "the current confirmed plan " + plan);
    assertEquals(
        PlanFreshness.PLAN_IS_CURRENT, onEdt(() -> view.unavailableReason(CommandFlow.PLAN)));
    assertNull(onEdt(() -> view.unavailableReason(CommandFlow.STAGING)));
  }

  private static JButton button(PlanGenerationPanel panel, String suffix) {
    return (JButton) named(panel, "planGeneration" + suffix);
  }

  private static JTextField limit(PlanGenerationPanel panel) {
    return (JTextField) named(panel, "planGenerationStage");
  }

  private static String result(PlanGenerationPanel panel) {
    return ((JTextArea) named(panel, "planGenerationSummary")).getText();
  }

  private static void screenshot(JComponent panel, String name, int width, int height)
      throws IOException {
    panel.setSize(width, height);
    layout(panel);
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      panel.paint(graphics);
    } finally {
      graphics.dispose();
    }
    var output = Files.createDirectories(Path.of(System.getProperty("studio.screenshots")));
    ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
  }

  private static void layout(Container component) {
    component.doLayout();
    for (var child : component.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static DemoSite localModel(Path root, String snapshot, String registry) throws Exception {
    var context =
        new LanguageContext(
            1,
            new LanguageContext.Input(snapshot, "client"),
            new LanguageContext.Input(registry, "client"));
    var fallback = new UnavailableLanguageServer();
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "context", "chosenContext" -> Optional.of(context);
                      default -> method.invoke(fallback, args);
                    });
    var constructor =
        DemoSite.class.getDeclaredConstructor(
            Path.class, LanguageServer.class, boolean.class, List.class);
    constructor.setAccessible(true);
    return constructor.newInstance(root, language, false, DemoSite.scanFiles(root));
  }

  private record Site(
      Path root,
      StudioPreferences preferences,
      String snapshot,
      String registry,
      LinkedBlockingQueue<Invocation> runs) {
    static Site create(Path temporary) throws Exception {
      var source = FIXTURES.resolve("one-box");
      var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
      for (var name : List.of("floor.ae", "site.ae"))
        Files.copy(source.resolve(name), root.resolve(name));
      var stagePlan = SiteArtifacts.read(FIXTURES.resolve("staged")).plans().getFirst();
      var snapshot = stagePlan.snapshot();
      var registry = stagePlan.registry();
      Files.writeString(
          Files.createDirectories(root.resolve(".ae/snapshots")).resolve(snapshot + ".json"), "{}");
      Files.copy(
          source.resolve(".ae/plans/" + SINGLE + "/registry.json"),
          Files.createDirectories(root.resolve(".ae/registry")).resolve(registry + ".json"));
      var preferences = new StudioPreferences(temporary.resolve("preferences/settings.properties"));
      return new Site(root, preferences, snapshot, registry, new LinkedBlockingQueue<>());
    }

    WorkspaceView open(Theme theme) throws Exception {
      var model = localModel(root, snapshot, registry);
      var view =
          onEdt(() -> {
            StudioTheme.install(theme);
            var mutations = new MutationRuns();
            return new WorkspaceView(
                model,
                path -> {},
                changed -> {},
                null,
                preferences,
                mutations,
                new LocalCommandRuns(mutations.ownership()),
                new SessionOperations(),
                LanguageStartup::forWorkspace,
                WorkspaceEngine.fixed(new Engine(root.resolve("ae"))));
          });
      awaitLoaded(view);
      return view;
    }

    PlanGenerationPanel form(WorkspaceView view, Runnable action) throws Exception {
      var panels = new LinkedBlockingQueue<PlanGenerationPanel>();
      SwingUtilities.invokeAndWait(() -> {
        view.configurePlanPanel(path -> {
          var panel = new PlanGenerationPanel(path, this::adapter, () -> {});
          panels.add(panel);
          return panel;
        });
        action.run();
      });
      var panel = panels.poll(10, TimeUnit.SECONDS);
      assertNotNull(panel, () -> "The plan form did not open: " + view.statusBar().message());
      // The factory publishes the identity. Drain the event that applies the real form defaults.
      SwingUtilities.invokeAndWait(() -> {});
      return panel;
    }

    void create(WorkspaceView view, String action, String initial, String stage, String id)
        throws Exception {
      var panel = form(view, () -> MenuBars.dispatch(view, action));
      try {
        assertEquals(initial, onEdt(() -> limit(panel).getText()));
        submit(view, panel, stage, id);
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }

    void clearStagingFromSummary(WorkspaceView view, Theme theme) throws Exception {
      awaitState(
          () ->
              buttonInSummary(view).getParent().isVisible()
                  && Actions.get(CommandFlow.STAGING)
                      .name()
                      .equals(buttonInSummary(view).getText()),
          "the stage action in the current plan summary");
      var panel = form(view, () -> buttonInSummary(view).doClick(0));
      try {
        onEdt(() -> {
          screenshot(view.planPane(), "plan-staging-summary-" + theme.id(), 300, 560);
          assertEquals(LIMIT, limit(panel).getText());
          assertTrue(button(panel, "OpenSaved").getParent().isVisible());
          assertNull(named(panel, "planGenerationRun"));
          limit(panel).setText("");
          var size = panel.getPreferredSize();
          screenshot(panel, "plan-staging-single-review-" + theme.id(), size.width, size.height);
          return null;
        });
        submit(view, panel, "", SINGLE);
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }

    private static JButton buttonInSummary(WorkspaceView view) {
      return (JButton) named(view.planPane(), "selectedPlanChangeStageLimit");
    }

    void assertReuseAfterReopen(Theme theme) throws Exception {
      var reopened = open(theme);
      try {
        awaitCurrent(reopened, SINGLE);
        var panel = form(reopened, () -> reopened.run(CommandFlow.STAGING));
        try {
          onEdt(() -> {
            assertEquals("", limit(panel).getText());
            assertNull(named(panel, "planGenerationRun"));
            assertTrue(button(panel, "OpenSaved").getParent().isVisible());
            var size = panel.getPreferredSize();
            screenshot(panel, "plan-staging-open-saved-" + theme.id(), size.width, size.height);
            button(panel, "OpenSaved").doClick(0);
            return null;
          });
          awaitState(
              () ->
                  panel.dismissed()
                      && reopened.statusBar().message().contains("Opened the saved plan"),
              "the matching plan to open");
          assertEquals(SINGLE, onEdt(reopened::selectedPlanId));
          assertTrue(runs.isEmpty());
          assertTrue(reopened.commandRuns().history(root, "planGeneration").isEmpty());
        } finally {
          SwingUtilities.invokeAndWait(panel::close);
        }
      } finally {
        SwingUtilities.invokeAndWait(reopened::dispose);
      }
    }

    private void submit(WorkspaceView view, PlanGenerationPanel panel, String stage, String id)
        throws Exception {
      var args =
          new ArrayList<>(
              List.of("--json", "plan", "--snapshot", snapshot, "--registry", registry));
      if (!stage.isEmpty()) args.addAll(List.of("--stage", stage));
      assertTrue(runs.isEmpty());
      SwingUtilities.invokeAndWait(() -> {
        limit(panel).setText(stage);
        assertTrue(button(panel, "Run").isEnabled());
        var command = (JTextArea) named(panel, "planGenerationPreview");
        assertTrue(command.getText().contains(String.join(" ", args)), command::getText);
        button(panel, "Run").doClick(0);
      });
      var invocation = runs.poll(10, TimeUnit.SECONDS);
      assertNotNull(invocation, () -> "No command started: " + onResult(panel));
      assertEquals(args, invocation.arguments());
      awaitState(
          () ->
              view.commandRuns().history(root, "planGeneration").stream()
                  .anyMatch(
                      entry -> entry.succeeded() && id.equals(entry.planConfirmation().planId())),
          "the exact reviewed command to complete");
    }

    private static String onResult(PlanGenerationPanel panel) {
      try {
        return onEdt(() -> result(panel));
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    }

    private PlanGenerationPanel.Run adapter() {
      return new PlanGenerationPanel.Run() {
        @Override
        public CommandReport run(Invocation invocation) {
          assertFalse(SwingUtilities.isEventDispatchThread());
          runs.add(invocation);
          var args = invocation.arguments();
          String id = args.contains("--stage") ? STAGED : SINGLE;
          try {
            write(id);
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
          return new CommandReport(
              "Plan created.",
              "",
              "",
              ProcessRunner.Lifecycle.notLaunched(),
              new CommandReport.Plan(new PlanEvents.Finished(id, ".ae/plans/" + id, List.of())));
        }

        @Override
        public void cancel() {}
      };
    }

    private void write(String id) throws IOException {
      var source =
          FIXTURES.resolve(id.equals(STAGED) ? "staged" : "one-box").resolve(".ae/plans/" + id);
      var destination = root.resolve(".ae/plans/" + id);
      if (Files.exists(destination)) return;
      try (var paths = Files.walk(source)) {
        for (var path : paths.toList()) {
          var target = destination.resolve(source.relativize(path));
          if (Files.isDirectory(path)) Files.createDirectories(target);
          else Files.copy(path, target);
        }
      }
    }
  }
}
