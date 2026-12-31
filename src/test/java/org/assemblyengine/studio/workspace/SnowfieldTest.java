package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.ReceiptNotePanel;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.plan.WorldPlanComparison;
import org.assemblyengine.studio.workspace.setup.SetupTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
class SnowfieldTest {
  @Test
  void shorteningThePostRemovesExactlyFourWritesAndReplanningReusesTheDestination(
      @TempDir Path directory) throws Exception {
    var site = directory.toRealPath();
    // Two chunks span the canopy. Their 129 snow layers from Y -64 end at Y 65.
    copyCapturedInputs(Path.of("src/test/resources/snowfield"), site);
    var region = new SiteState.Region("minecraft:overworld", 0, 6, 2, 1);
    SetupTestHooks.createStarterExample(
        site, region, new ServerInfo.Dimension(region.dimension(), -64, 384));

    var executable = Path.of(System.getenv("AE_TEST_RUNTIME"), "ae");
    WorldServeFixture.convert(executable, site);
    var scope = WorldServeFixture.scope(executable, site);
    var inputs = StoredInputs.list(scope);
    var snapshot = CommandTestHooks.newestSnapshot(inputs).orElseThrow().digest();
    var registry = inputs.newestRegistry().orElseThrow().digest();
    var command =
        PlanGeneration.invocation(executable, site, snapshot, registry, "10", scope.world())
            .with(Engine.of(executable))
            .inWorld(scope.inspection());
    var post = site.resolve("bay/plots/post.ae");
    var revised = Files.readString(post);
    Files.writeString(post, revised.replace("14, 70, 99", "14, 66, 99"));
    var before = make(command);
    Files.writeString(post, revised);
    var after = make(command);
    assertNotEquals(before, after);

    var renders = renderIfAssetsAvailable(scope, after, command.executable());
    assertReplanReusesDestination(site, after, command, renders);
    var comparison = assertRemovedPostWrites(scope, before, after);
    assertShortenedPostCells(scope, after);
    writeEvidence(snapshot, registry, comparison, renders);
    if (renders.isEmpty()) installInspectionImages(site, after);
    checkInspection(scope, after);
  }

  private static void copyCapturedInputs(Path fixture, Path site) throws Exception {
    Files.copy(fixture.resolve("site.ae"), site.resolve("site.ae"));
    for (var store : List.of("registry", "manifests", "snapshots")) {
      var destination = Files.createDirectories(site.resolve(".ae").resolve(store));
      try (var files = Files.list(fixture.resolve(".ae").resolve(store))) {
        for (var path :
            files.filter(f -> f.getFileName().toString().matches("[0-9a-f]{64}\\.json")).toList())
          Files.copy(path, destination.resolve(path.getFileName()));
      }
    }
  }

  private static Map<Path, byte[]> renderIfAssetsAvailable(
      SiteScope scope, String plan, Path executable) throws Exception {
    var site = scope.root();
    var assets = System.getenv("STUDIO_NEXT_TEXTURES");
    if (assets == null || assets.isBlank()) return Map.of();
    var renders = new LinkedHashMap<Path, byte[]>();
    for (String view : List.of("top", "iso")) {
      var render =
          RenderGeneration.invocation(
                  executable,
                  site,
                  plan,
                  Path.of(assets).toAbsolutePath().toString(),
                  view,
                  "change")
              .inWorld(scope.inspection())
              .with(Engine.of(executable));
      var result = new RenderGeneration().runOutcome(render);
      assertTrue(result.rendered(), result.report().summary());
      var image =
          site.resolve(".ae-world/plans")
              .resolve(plan)
              .resolve("renders")
              .resolve(view + ".change.png");
      assertNotNull(ImageIO.read(image.toFile()), image.toString());
      renders.put(image, Files.readAllBytes(image));
    }
    return renders;
  }

  private static void assertReplanReusesDestination(
      Path site, String plan, Invocation command, Map<Path, byte[]> renders) throws Exception {
    assertEquals(plan, make(command));
    for (var entry : renders.entrySet())
      assertArrayEquals(
          entry.getValue(), Files.readAllBytes(entry.getKey()), entry.getKey().toString());
    try (var plans = Files.list(site.resolve(".ae-world/plans"))) {
      assertEquals(2, plans.filter(p -> p.getFileName().toString().startsWith("p-")).count());
    }
  }

  private static String assertRemovedPostWrites(SiteScope scope, String before, String after)
      throws Exception {
    var comparison = WorldPlanComparison.describe(scope, before, after);
    assertTrue(comparison.contains("Only in From: 4"), comparison);
    assertTrue(comparison.contains("Only in To: 0"), comparison);
    assertTrue(comparison.contains("Different in both plans: 0"), comparison);
    for (int y = 66; y < 70; y++)
      assertTrue(comparison.contains("(14, " + y + ", 99)"), comparison);
    assertEquals(31, PlanInspection.inspect(scope.world(), before).cells().cells().size());
    return comparison;
  }

  private static void assertShortenedPostCells(SiteScope scope, String plan) throws Exception {
    var expected = new HashMap<List<Integer>, String>();
    for (int y = 70; y < 88; y++) expected.put(List.of(14, y, 99), "minecraft:stone");
    for (int x = 14; x <= 16; x++)
      for (int z = 99; z <= 101; z++) expected.put(List.of(x, 88, z), "minecraft:glass");
    for (var cell : PlanInspection.inspect(scope.world(), plan).cells().cells()) {
      var position = List.of(cell.x(), cell.y(), cell.z());
      assertEquals(PlanCells.Kind.WRITE, cell.kind(), position::toString);
      assertEquals("minecraft:air", cell.from().block(), position::toString);
      assertEquals(expected.remove(position), cell.to().block(), position::toString);
    }
    assertTrue(expected.isEmpty(), () -> "Missing writes: " + expected);
  }

  private static void writeEvidence(
      String snapshot, String registry, String comparison, Map<Path, byte[]> renders)
      throws Exception {
    var output = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
    var attachments = new StringBuilder();
    for (var entry : renders.entrySet()) {
      var digest = MessageDigest.getInstance("SHA-256").digest(entry.getValue());
      attachments
          .append("Unchanged after replanning: ")
          .append(entry.getKey().getFileName())
          .append(" ")
          .append(HexFormat.of().formatHex(digest))
          .append("\n");
    }
    Files.writeString(
        output.resolve("snowfield.txt"),
        "ae --json plan --snapshot "
            + snapshot
            + " --registry "
            + registry
            + " --assembly bay --stage 10\n"
            + comparison
            + "\n"
            + attachments);
  }

  // The stale selection check only needs two published images, independent of Engine rendering.
  private static void installInspectionImages(Path site, String plan) throws Exception {
    var directory =
        Files.createDirectories(site.resolve(".ae-world/plans").resolve(plan).resolve("renders"));
    var entries = new ArrayList<String>();
    for (var view : List.of("iso", "top")) {
      var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
      image.setRGB(0, 0, view.equals("iso") ? 0xffffff : 0);
      var file = directory.resolve(view + ".change.png");
      assertTrue(ImageIO.write(image, "png", file.toFile()));
      var digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
      entries.add(
          """
          {"assets":"sha256:%s","fallbacks":0,"frame":{"max":[16,88,101],"min":[14,70,99]},
           "image":"change","plan_fallbacks":0,"sha256":"sha256:%s","unknown":0,
           "unknown_margin":0,"view":"%s"}
          """
              .formatted("0".repeat(64), HexFormat.of().formatHex(digest), view));
    }
    Files.writeString(
        directory.resolve("renders.json"),
        """
        {"images":[%s],"plan_id":"%s"}
        """
            .formatted(String.join(",", entries), plan)
            .replaceAll("\\s+", ""));
  }

  private static void checkInspection(SiteScope scope, String plan) throws Exception {
    var site = scope.root();
    var preferences = new StudioPreferences(site.resolve(".studio-test/preferences.properties"));
    var defaults =
        CommandTestHooks.loadDefaults(
            scope,
            preferences,
            null,
            SiteState.empty(),
            java.util.EnumSet.allOf(CommandForm.class));
    var top = ".ae-world/plans/" + plan + "/renders/top.change.png";
    // World notes build their own runner. Observe the actual process boundary instead.
    var marker = site.resolve(".studio-test/inspection-launched");
    Files.createDirectories(marker.getParent());
    var executable =
        Files.writeString(
            marker.resolveSibling("ae"),
            "#!/bin/sh\n: > .studio-test/inspection-launched\nexit 1\n");
    assertTrue(executable.toFile().setExecutable(true));
    var owner = new LocalCommandRuns();
    var dialog =
        new FutureTask<>(() -> {
          StudioTheme.install(Theme.DARK);
          var panel = CommandTestHooks.notePanel(site, () -> {});
          LocalCommandPanel.withOwner(panel, owner);
          LocalCommandPanel.withEngine(panel, WorkspaceEngine.fixed(Engine.of(executable)));
          LocalCommandPanel.withDefaults(panel, defaults);
          StudioDeskTest.find(panel, JComboBox.class, "receiptNotePlanPicker")
              .setSelectedItem(plan);
          StudioDeskTest.find(panel, JTextField.class, "receiptNoteBy").setText("inspector");
          return panel;
        });
    SwingUtilities.invokeAndWait(dialog);
    var panel = dialog.get();
    try {
      var renders = CommandTestHooks.savedRenders(defaults, plan);
      assertEquals(
          2, renders.size(), () -> RenderInspection.inspect(scope.world(), plan).toString());
      SwingUtilities.invokeAndWait(() -> selectTopRender(panel, renders, top));

      // The local file changes while the panel is open. The earlier selection is no longer proof.
      var image = site.resolve(top);
      var changed = Files.getLastModifiedTime(image).toMillis() + 2000;
      Files.copy(
          image.resolveSibling("iso.change.png"), image, StandardCopyOption.REPLACE_EXISTING);
      Files.setLastModifiedTime(image, FileTime.fromMillis(changed));
      SwingUtilities.invokeAndWait(
          () -> StudioDeskTest.find(panel, JButton.class, "receiptNoteRun").doClick(0));

      var entry = owner.history(site, "receiptNote").getFirst();
      awaitPreflight(entry);
      var problem =
          "top.change.png changed after you selected it. Look at it again, then select it.";
      assertTrue(Files.notExists(marker), entry::resultText);
      assertFalse(entry.launched(), entry::resultText);
      assertTrue(entry.resultText().contains(problem), entry::resultText);

      // Preflight queues the selection update on the event thread before publishing its result.
      SwingUtilities.invokeAndWait(() -> {
        var run = StudioDeskTest.find(panel, JButton.class, "receiptNoteRun");
        assertTrue(
            StudioDeskTest.find(panel, JList.class, "receiptNoteAvailableRenders")
                .isSelectionEmpty());
        assertFalse(Buttons.acts(run));
        assertEquals(problem, CommandTestHooks.inputProblem(panel));
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static void selectTopRender(ReceiptNotePanel panel, List<?> renders, String top) {
    JList<?> available = StudioDeskTest.find(panel, JList.class, "receiptNoteAvailableRenders");
    var run = StudioDeskTest.find(panel, JButton.class, "receiptNoteRun");
    assertNotNull(available, "The render picker should be visible.");
    assertEquals(2, available.getModel().getSize());
    assertTrue(available.isSelectionEmpty());
    assertFalse(Buttons.acts(run));
    assertEquals("Select at least one render you inspected.", CommandTestHooks.inputProblem(panel));

    var selected =
        renders.stream()
            .filter(render -> CommandTestHooks.renderPath(render).equals(top))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing saved render: " + top));
    int index = renders.indexOf(selected);
    assertRenderRow(available, index, selected);
    available.setSelectedIndex(index);
    assertTrue(Buttons.acts(run));
    assertEquals(List.of(selected), available.getSelectedValuesList());
  }

  private static <T> void assertRenderRow(JList<T> available, int index, Object expected) {
    var value = available.getModel().getElementAt(index);
    assertEquals(expected, value);
    var label =
        assertInstanceOf(
            JLabel.class,
            available
                .getCellRenderer()
                .getListCellRendererComponent(available, value, index, false, false));
    assertEquals(CommandTestHooks.renderFilename(expected), label.getText());
    assertEquals(CommandTestHooks.renderPath(expected), label.getToolTipText());
    assertEquals(
        CommandTestHooks.renderPath(expected),
        label.getAccessibleContext().getAccessibleDescription());
  }

  private static void awaitPreflight(LocalCommandRuns.Entry entry) throws InterruptedException {
    var finished = new CountDownLatch(1);
    Runnable observe =
        () -> {
          if (!entry.running()) finished.countDown();
        };
    entry.subscribe(observe);
    try {
      // The worker can finish before the click returns to the test thread.
      observe.run();
      assertTrue(finished.await(10, TimeUnit.SECONDS), "The inspection preflight did not finish.");
    } finally {
      entry.unsubscribe(observe);
    }
  }

  private static String make(Invocation command) {
    var result = new PlanGeneration(command.world()).run(command);
    var plan = assertInstanceOf(CommandReport.Plan.class, result.observation(), result.summary());
    return assertInstanceOf(PlanEvents.Finished.class, plan.result(), result.summary()).planId();
  }
}
