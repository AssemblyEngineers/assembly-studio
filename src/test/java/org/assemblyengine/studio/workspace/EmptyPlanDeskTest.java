package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.StudioDeskTest.find;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.demo.DeskSiteFixture;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.plan.PlanGenerationPanel;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class EmptyPlanDeskTest {
  private static final Path SOURCE =
      Path.of("app/src/test/resources/contracts/plan-directory/adopt-all-in-place");
  private static final String DISMISS = "statusRecovery";
  private static final String IN_PLACE = "nothing_written";

  /// Each window's answers to what it asks, kept until the window is gone.
  private static final Map<WorkspaceView, StandIns> STAND_INS =
      Collections.synchronizedMap(new WeakHashMap<>());

  @TempDir Path temporary;

  private static StandIns standIns(WorkspaceView view) {
    return STAND_INS.get(view);
  }

  @Test
  void alreadyInPlaceSurvivesDelayedCatalogAnotherPlanAndReopening() throws Exception {
    var site = Site.create(temporary, List.of("footing"));
    var plan = SavedPlan.empty(List.of("footing"), site.snapshot(), site.registry());
    var other = SavedPlan.empty(List.of("other"), site.snapshot(), site.registry());
    var view = site.open();
    try {
      var catalogs = new LinkedBlockingQueue<Runnable>();
      edt(() -> standIns(view).catalog.set(catalogs::add));
      site.createPlan(view, site.publish(plan, List.of(finding("footing", IN_PLACE))));
      await(
          () -> plan.id().equals(view.planPane().selectedPlanId()),
          "the command result to open ahead of the catalog");
      assertEquals(CommandTestHooks.NO_CELLS, edt(() -> applyReason(view)));
      publishCatalogs(view, catalogs);
      awaitInPlace(view, plan);
      edt(() -> {
        assertEquals(
            "Plan created. 1 element is already in the world.", view.statusBar().message());
        find(view, JButton.class, DISMISS).doClick(0);
        assertInPlace(view, plan);
      });
      other.write(site.root());
      var earlier =
          Files.getLastModifiedTime(plan.manifestFile(site.root())).toInstant().minusSeconds(60);
      Files.setLastModifiedTime(other.manifestFile(site.root()), FileTime.from(earlier));
      edt(view::refreshArtifacts);
      await(() -> rows(view).getModel().getSize() == 2, "both plans to be listed");
      verifySelectionAndCurrentCard(view, plan, other);
    } finally {
      close(view);
    }
    var preferences = new StudioPreferences(site.settings());
    var date =
        SiteStateStore.open(preferences.siteStatesDirectory(), site.root())
            .load()
            .dates()
            .get(plan.id());
    assertNotNull(date, "the plan's remembered date");
    assertEquals(PlanInspection.inspect(site.root(), plan.id()).version(), date.inPlaceManifest());
    var reopened = site.open();
    try {
      assertTrue(reopened.commandRuns().history(site.root(), "planGeneration").isEmpty());
      verifySelectionAndCurrentCard(reopened, plan, other);
      edt(() -> reopened.dockHost().closePane("view3d"));
      capture(reopened, "history");
      edt(() -> reopened.run("studio.plan-current"));
      capture(reopened, "current");
    } finally {
      close(reopened);
    }
    checkSameIdReplacement(site, plan);
  }

  private static void checkSameIdReplacement(Site site, SavedPlan plan) throws Exception {
    var file = plan.manifestFile(site.root());
    var modified = Files.getLastModifiedTime(file);
    Files.writeString(file, plan.manifest().replace("e".repeat(64), "f".repeat(64)));
    Files.setLastModifiedTime(file, modified);
    var reopened = site.open();
    try {
      selectPlan(reopened, plan.id());
      edt(() -> {
        assertEquals(CommandTestHooks.NO_CELLS, applyReason(reopened));
        assertNoToolbarCellActions(reopened);
        reopened.run("studio.plan-current");
        assertFalse(currentDesign(reopened).contains(PlanEvidence.IN_WORLD));
      });
    } finally {
      close(reopened);
    }
  }

  @Test
  void aPlanOfSiteSettingsKeepsTheNewDesignAction() throws Exception {
    var site = Site.create(temporary, List.of());
    var blank = SavedPlan.empty(List.of(), site.snapshot(), site.registry());
    var view = site.open();
    try {
      site.createPlan(view, site.publish(blank, List.of()));
      await(
          () ->
              CommandTestHooks.NO_ELEMENTS.equals(applyReason(view))
                  && find(view.workspaceToolbar(), JButton.class, "workspaceNewDesign") != null,
          "guidance to add a design");
      edt(() -> {
        assertNoToolbarCellActions(view);
        view.run("studio.plan-current");
        assertEquals("Add a design before creating a plan.", currentDesign(view));
      });
    } finally {
      close(view);
    }
  }

  private enum Unproven {
    PARTIAL,
    WRONG_NAME,
    DUPLICATE_MANIFEST_NAME,
    NO_EFFECT,
    OTHER_SNAPSHOT
  }

  @ParameterizedTest
  @EnumSource(Unproven.class)
  void emptyCellsCannotStandInForCompleteEvidence(Unproven reason) throws Exception {
    var site = Site.create(temporary, List.of("footing", "wall"));
    var names =
        reason == Unproven.DUPLICATE_MANIFEST_NAME
            ? List.of("footing", "footing")
            : site.elements();
    var snapshot = reason == Unproven.OTHER_SNAPSHOT ? "d".repeat(64) : site.snapshot();
    var plan = SavedPlan.empty(names, snapshot, site.registry());
    var findings =
        switch (reason) {
          case PARTIAL -> List.of(finding("footing", IN_PLACE), finding("footing", IN_PLACE));
          case WRONG_NAME -> List.of(finding("footing", IN_PLACE), finding("roof", IN_PLACE));
          case NO_EFFECT -> List.of(finding("footing", IN_PLACE), finding("wall", "sets_no_cells"));
          default -> List.of(finding("footing", IN_PLACE), finding("wall", IN_PLACE));
        };
    var view = site.open();
    try {
      site.createPlan(view, site.publish(plan, findings));
      await(() -> !applyReason(view).isEmpty(), "the saved plan decision");
      assertEquals(
          reason == Unproven.DUPLICATE_MANIFEST_NAME
              ? "The saved plan is not valid."
              : CommandTestHooks.NO_CELLS,
          edt(() -> applyReason(view)));
      var entry = view.commandRuns().history(site.root(), "planGeneration").getLast();
      assertNull(entry.inPlaceManifest());
      edt(() -> assertNoToolbarCellActions(view));
    } finally {
      close(view);
    }
  }

  private static Map<String, Object> finding(String name, String cause) {
    return Map.of(
        "name",
        name,
        "cause",
        cause,
        "code",
        "AE5007",
        "message",
        name + " wrote nothing: " + cause + ".");
  }

  private static void publishCatalogs(WorkspaceView view, LinkedBlockingQueue<Runnable> catalogs)
      throws Exception {
    var publication = catalogs.poll(10, TimeUnit.SECONDS);
    assertNotNull(publication);
    edt(() -> {
      standIns(view).catalog.set(Runnable::run);
      publication.run();
      catalogs.forEach(Runnable::run);
    });
  }

  private static void verifySelectionAndCurrentCard(
      WorkspaceView view, SavedPlan plan, SavedPlan other) throws Exception {
    selectPlan(view, other.id());
    assertEquals(CommandTestHooks.NO_CELLS, edt(() -> applyReason(view)));
    edt(() -> {
      view.run("studio.plan-current");
      assertTrue(currentDesign(view).startsWith("Current plan " + plan.id()), currentDesign(view));
      assertTrue(currentDesign(view).contains(PlanEvidence.IN_WORLD), currentDesign(view));
      assertNoToolbarCellActions(view);
    });
    selectPlan(view, plan.id());
    awaitInPlace(view, plan);
    edt(() -> assertInPlace(view, plan));
  }

  private static void selectPlan(WorkspaceView view, String id) throws Exception {
    edt(() -> view.run("studio.plan-history"));
    edt(() -> view.run("plan.show-history"));
    await(() -> rows(view).getModel().getSize() == 2, "the plan history");
    edt(() -> {
      var records = rows(view);
      for (int index = 0; index < records.getModel().getSize(); index++) {
        var row = PlanTestHooks.rowId(records.getModel().getElementAt(index));
        if (row.equals(id)) {
          records.setSelectedIndex(index);
          return;
        }
      }
      throw new AssertionError(id + " is absent from history");
    });
    await(() -> id.equals(view.planPane().selectedPlanId()), "to open " + id);
  }

  private static void awaitInPlace(WorkspaceView view, SavedPlan plan) throws Exception {
    await(
        () ->
            plan.id().equals(view.planPane().selectedPlanId())
                && PlanEvidence.IN_WORLD.equals(applyReason(view))
                && !view.toolbarCommands().contains(CommandFlow.APPLY),
        "the already-in-place decision");
  }

  private static void assertInPlace(WorkspaceView view, SavedPlan plan) {
    assertEquals(PlanEvidence.IN_WORLD, applyReason(view));
    assertEquals(plan.id(), view.planPane().selectedPlanId());
    for (var name : List.of("applyPlan", "renderPlan")) {
      // Blocked, not disabled: a keyboard user reaches it and hears why, and pressing does nothing.
      var button = find(view.planPane(), JButton.class, name);
      assertTrue(Buttons.isBlocked(button), name);
      var pressed = new AtomicInteger();
      button.addActionListener(event -> pressed.incrementAndGet());
      button.doClick(0);
      assertEquals(0, pressed.get(), name);
    }
    view.run("plan.show-history");
    assertTrue(selectedRowDescription(rows(view)).contains(PlanTestHooks.IN_WORLD));
    assertNoToolbarCellActions(view);
  }

  private static <T> String selectedRowDescription(JList<T> rows) {
    return rows.getCellRenderer()
        .getListCellRendererComponent(
            rows, rows.getSelectedValue(), rows.getSelectedIndex(), true, false)
        .getAccessibleContext()
        .getAccessibleName();
  }

  private static void assertNoToolbarCellActions(WorkspaceView view) {
    assertNull(find(view.workspaceToolbar(), JButton.class, "workspaceApply"));
    assertNull(find(view.workspaceToolbar(), JButton.class, "workspaceRender"));
  }

  private static JList<?> rows(WorkspaceView view) {
    return find(view.planPane(), JList.class, "planRecords");
  }

  private static String currentDesign(WorkspaceView view) {
    return find(view, JTextComponent.class, "currentDesignPlanStatus").getText();
  }

  private static String applyReason(WorkspaceView view) {
    var reason = find(view.planPane(), JTextComponent.class, "selectedPlanApplyReason");
    return reason == null ? "" : reason.getText();
  }

  private static void close(WorkspaceView view) throws Exception {
    edt(view::dispose);
    WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
        .completion()
        .get(10, TimeUnit.SECONDS);
  }

  private static void capture(WorkspaceView view, String surface) throws Exception {
    var directory = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
    for (var theme : Theme.values()) {
      var image =
          edt(() -> {
            StudioTheme.switchTo(theme);
            StudioTheme.refreshTree(view);
            view.setSize(1150, 700);
            layout(view);
            var shot =
                new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
            var graphics = shot.createGraphics();
            try {
              view.printAll(graphics);
            } finally {
              graphics.dispose();
            }
            return shot;
          });
      ImageIO.write(
          image,
          "png",
          directory
              .resolve("plan-already-in-place-" + surface + "-" + theme.id() + ".png")
              .toFile());
    }
  }

  private static void layout(Container root) {
    root.doLayout();
    for (var child : root.getComponents())
      if (child.isVisible() && child instanceof Container container) layout(container);
  }

  private static void await(BooleanSupplier ready, String description) throws Exception {
    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      if (edt(ready::getAsBoolean)) return;
      Thread.sleep(20);
    }
    throw new AssertionError("Timed out waiting for " + description);
  }

  private static void edt(Runnable action) throws Exception {
    edt(() -> {
      action.run();
      return null;
    });
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private record Site(
      Path root, Path settings, String snapshot, String registry, List<String> elements) {
    static Site create(Path temporary, List<String> elements) throws IOException {
      var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
      Files.copy(SOURCE.resolve("site.ae"), root.resolve("site.ae"));
      for (int index = 0; index < elements.size(); index++) {
        String name = elements.get(index);
        Files.writeString(
            root.resolve(name + ".ae"),
            """
            cells %s {
              box = { min = [%d, -2, 0] max = [%d, -2, 0] }
              block = "minecraft:stone"
            }
            """
                .formatted(name, index, index));
      }
      var source = SiteArtifacts.read(SOURCE).plans().getFirst();
      copyInput(root, "snapshots", source.snapshot());
      copyInput(root, "registry", source.registry());
      return new Site(
          root,
          temporary.resolve("settings/preferences.properties"),
          source.snapshot(),
          source.registry(),
          elements);
    }

    private static void copyInput(Path root, String folder, String digest) throws IOException {
      var path = Path.of(".ae", folder, digest + ".json");
      Files.createDirectories(root.resolve(path).getParent());
      Files.copy(SOURCE.resolve(path), root.resolve(path));
    }

    WorkspaceView open() throws Exception {
      var preferences = new StudioPreferences(settings);
      var site = DeskSiteFixture.local(root, language());
      // Answered before it opens, so a run on a real display is not left with the trust question.
      preferences.setSiteTrust(site.root(), false);
      var standIns = new StandIns();
      var view =
          edt(() -> {
            StudioTheme.install(Theme.LIGHT);
            var original = WorkspaceView.hostFactory;
            StudioDesk.install();
            try {
              var mutations = new MutationRuns();
              return WorkspaceView.of(site)
                  .changeTheme(theme -> {})
                  .preferences(preferences)
                  .mutationRuns(mutations)
                  .engine(WorkspaceEngine.fixed(new Engine(root.resolve("ae"))))
                  .prompts(standIns.prompts())
                  .deliveries(standIns.deliveries())
                  .build();
            } finally {
              WorkspaceView.hostFactory = original;
            }
          });
      STAND_INS.put(view, standIns);
      await(() -> !view.loading() && view.hasPlanInputs(), "the local workspace");
      edt(view::stopWatchingSiteForTest);
      return view;
    }

    private LanguageServer language() {
      var context =
          new LanguageContext(
              1,
              new LanguageContext.Input(snapshot, "client"),
              new LanguageContext.Input(registry, "client"));
      var declarations =
          elements.stream()
              .map(
                  name -> new LanguageServer.Element(name, "cells", null, name + ".ae", 0, 3, null))
              .toList();
      var fallback = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "context", "chosenContext" -> Optional.of(context);
                    case "designCurrent" -> true;
                    case "elements" -> declarations;
                    default -> method.invoke(fallback, args);
                  });
    }

    void createPlan(WorkspaceView view, PlanTestHooks.GenerationRun worker) throws Exception {
      var exported = new LinkedBlockingQueue<PlanGenerationPanel>();
      edt(() -> {
        view.configurePlanPanel(path -> {
          var panel = PlanTestHooks.planGenerationPanel(path, () -> worker, () -> {});
          exported.add(panel);
          return panel;
        });
        view.run(CommandFlow.PLAN);
      });
      var panel = exported.poll(10, TimeUnit.SECONDS);
      assertNotNull(panel, () -> view.statusBar().message());
      try {
        edt(() -> {
          var run = find(panel, JButton.class, "planGenerationRun");
          assertNotNull(run);
          assertTrue(Buttons.acts(run));
          run.doClick(0);
        });
        await(panel::dismissed, "Create plan to open the saved result");
      } finally {
        edt(panel::close);
      }
    }

    PlanTestHooks.GenerationRun publish(SavedPlan plan, List<Map<String, Object>> findings) {
      return new PlanTestHooks.GenerationRun() {
        @Override
        public CommandReport run(Invocation invocation) {
          try {
            plan.write(root);
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
          var args = invocation.arguments();
          var start =
              Map.of(
                  "event",
                  "started",
                  "command",
                  "plan",
                  "snapshot",
                  args.get(3),
                  "registry",
                  args.get(5));
          var end =
              Map.of(
                  "event",
                  "finished",
                  "plan_id",
                  plan.id(),
                  "path",
                  ".ae/plans/" + plan.id(),
                  "findings",
                  findings);
          var stdout = Json.encode(start) + "\n" + Json.encode(end) + "\n";
          var parsed = (PlanEvents.Finished) PlanEvents.parse(stdout, 0, snapshot, registry);
          return new CommandReport(
              "Plan created.",
              stdout,
              "",
              ProcessRunner.Lifecycle.notLaunched(),
              new CommandReport.Plan(parsed.released(false)));
        }

        @Override
        public void cancel() {}
      };
    }
  }

  private record SavedPlan(String id, String manifest, String registry) {
    private static final String ORDER = "{\"units\":[]}";

    static SavedPlan empty(List<String> elements, String snapshot, String registry)
        throws NoSuchAlgorithmException {
      var manifest =
          new TreeMap<String, Object>(
              Map.of(
                  "blocking",
                  false,
                  "dimension",
                  "minecraft:overworld",
                  "elements",
                  elements,
                  "files",
                  new TreeMap<>(
                      Map.of(
                          "order.json", fingerprint(ORDER), "registry.json", "sha256:" + registry)),
                  "model",
                  fingerprint(Json.encode(elements)),
                  "roles",
                  Map.of()));
      var id = "p-" + fingerprint(Json.encode(manifest)).substring(7, 23);
      manifest.put("plan_id", id);
      manifest.put(
          "info",
          new TreeMap<>(
              Map.of(
                  "snapshot",
                  "sha256:" + snapshot,
                  "engine",
                  Map.of("build", "sha256:" + "e".repeat(64)))));
      return new SavedPlan(id, Json.encode(manifest), registry);
    }

    void write(Path root) throws IOException {
      var file = manifestFile(root);
      var directory = Files.createDirectories(file.getParent());
      Files.copy(
          root.resolve(".ae/registry/" + registry + ".json"), directory.resolve("registry.json"));
      Files.writeString(directory.resolve("order.json"), ORDER);
      Files.writeString(file, manifest);
    }

    Path manifestFile(Path root) {
      return root.resolve(".ae/plans").resolve(id).resolve("manifest.json");
    }

    private static String fingerprint(String text) throws NoSuchAlgorithmException {
      return "sha256:"
          + HexFormat.of()
              .formatHex(
                  MessageDigest.getInstance("SHA-256")
                      .digest(text.getBytes(StandardCharsets.UTF_8)));
    }
  }
}
