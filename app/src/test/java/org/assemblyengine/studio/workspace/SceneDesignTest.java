package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The design layer joined to the workspace: a click on a cell selects its element and shows its
/// source, a selection made anywhere marks its cells, and the readout says what is true of the
/// layer, against a stand-in for `ae serve` that holds hand-written design cells.
class SceneDesignTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Camera PICK_POSE = Camera.initial();
  private static final String TILE_KEY =
      "b427550bfcd0b3c0509d147bd023af44f7434766b8bd85a63de3e4c6528ac2cb";
  private static final String DESIGN_TILE_KEY = "ab".repeat(32);
  private static final String ASSETS =
      "sha256:5bfeac6b3091e878888dc76a9d6ba78ac96998845f80141e872b24f561524db5";
  private static final Path ARCHIVE =
      ROOT.resolve(
          "app/src/test/resources/org/assemblyengine/studio/view3d/scene-tiles/assets.zip");
  private static final String SNAPSHOT = "aa11";
  private static final String HEAD =
      "{\"box\":{\"count_x\":8,\"count_z\":8,\"cx\":640,\"cz\":320},\"chunks\":[]}";
  private static final String COMPILE = "c".repeat(64);

  @TempDir Path temp;

  private final AtomicReference<Optional<String>> compile =
      new AtomicReference<>(Optional.of(COMPILE));
  private final AtomicBoolean stale = new AtomicBoolean();
  private final AtomicReference<LanguageServer.State> state =
      new AtomicReference<>(LanguageServer.State.READY);
  private final LanguageServer lsp = server();
  private final Channel channel = new Channel();
  private final List<TileStreamer> made = new CopyOnWriteArrayList<>();
  private final List<String> revealed = new CopyOnWriteArrayList<>();
  private final ElementSelection selection = new ElementSelection();
  private View3dPane pane;
  private LocalScene scene;

  @AfterEach
  void closeEverything() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (scene != null) scene.close();
      if (pane != null) pane.close();
    });
    for (var streamer : made) streamer.close();
  }

  @Test
  void aClickSelectsTheOwnerAndShowsItsSourceAndEmptyWorldClearsTheSelection() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    click();
    await(() -> "floor".equals(selection.current()));
    assertEquals(List.of("floor"), revealed);
    assertTrue(text().contains("Selected floor at "), text());
    assertTrue(text().contains("X 10302, Y 70, Z 5180."), text());

    // A cell of a conflict selects the first contender, and the readout names the others.
    look(10310.5, 70.5, 5180.5);
    click();
    await(() -> "road".equals(selection.current()));
    assertTrue(text().contains("Selected road. It overlaps wall, yard"), text());

    // A cell held out is picked as any other.
    look(10320.5, 70.5, 5180.5);
    click();
    await(() -> "annex".equals(selection.current()));
    assertTrue(text().contains("This cell is held back from the plan."), text());

    // Empty space away from declarations clears the pick without jumping to source.
    int shown = revealed.size();
    look(10330.5, 70.5, 5190.5);
    click();
    flush();
    assertNull(selection.current());
    assertEquals(shown, revealed.size());
    assertFalse(text().contains("held back"), "the account of the old pick is cleared");
  }

  @Test
  void addAnnotationByClickUsesTheExistingCellPickAndDoesNotSelectItsElement() throws Exception {
    start();
    look(10303.0, 70.5, 5180.5);
    Files.writeString(channel.site.resolve("site.ae"), "site = {}\n");
    var saved =
        new AtomicReference<CompletableFuture<org.assemblyengine.studio.proposal.Annotation>>();
    var annotations = new AnnotationsPanel[1];
    try (var pins = new org.assemblyengine.studio.view3d.AnnotationLayer(() -> {})) {
      SwingUtilities.invokeAndWait(() -> {
        var actions =
            new org.assemblyengine.studio.actions.ActionContext() {
              public void run(String id) {
                annotations[0].run(id);
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            };
        annotations[0] =
            new AnnotationsPanel(
                org.assemblyengine.studio.demo.DemoSite.openLocal(channel.site),
                pins,
                pane,
                actions);
        annotations[0].picker(scene::annotationAt);
        annotations[0].addPromptForTest(
            at -> saved.set(annotations[0].addAt(at, "Check this floor.")));
        annotations[0].run("annotations.add-by-click");
      });
      try {
        click();
        var note = saved.get().get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(
            new org.assemblyengine.studio.proposal.Annotation.Position(10303, 70, 5180),
            note.at().orElseThrow());
        assertEquals(
            List.of(note), org.assemblyengine.studio.proposal.Annotations.read(channel.site));
        assertTrue(revealed.isEmpty(), "the add mode consumes the pick before element selection");
        click();
        await(() -> "floor".equals(selection.current()));
      } finally {
        SwingUtilities.invokeAndWait(annotations[0]::close);
      }
    }
  }

  @Test
  void aSelectionFromAnySurfaceMarksItsCellsWithoutAskingForTilesAgain() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    await(() -> made.get(0).design().tilesHeld() > 0);
    // The move's own requests must all be made before the count is taken, or a late batch for
    // the move would be counted against the highlight.
    await(() -> onEventThread(() -> !scene.drivePending()) && made.get(0).idle());
    var layer = made.get(0).design();
    int asked = channel.tileRequests();
    int cellsAsked = channel.cellRequests();

    SwingUtilities.invokeAndWait(() -> selection.select("annex"));
    await(() -> !layer.highlightMeshes().isEmpty());
    assertEquals("annex", layer.highlighted());

    SwingUtilities.invokeAndWait(() -> selection.select("floor"));
    await(() -> layer.highlighted().equals("floor") && !layer.highlightMeshes().isEmpty());
    SwingUtilities.invokeAndWait(() -> selection.select("nobody"));
    await(() -> layer.highlightMeshes().isEmpty());
    SwingUtilities.invokeAndWait(() -> selection.select(null));
    assertNull(layer.highlighted());

    assertEquals(asked, channel.tileRequests(), "a highlight is not a request for tiles");
    assertEquals(cellsAsked, channel.cellRequests());
  }

  @Test
  void aCameraMoveIsPendingUntilItsRequestsAreMade() throws Exception {
    start();
    await(() -> onEventThread(() -> !scene.drivePending()));
    // With the event thread held, the pause ends and its event waits behind this task. The move has
    // not driven the streamer yet, so it must still count as pending.
    var pendingWhenPauseEnded = new boolean[1];
    SwingUtilities.invokeAndWait(() -> {
      pane.zoomIn();
      try {
        Thread.sleep(150);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
      pendingWhenPauseEnded[0] = scene.drivePending();
    });
    assertTrue(pendingWhenPauseEnded[0], "the move's requests are still to come");
    await(() -> onEventThread(() -> !scene.drivePending()));
  }

  @Test
  void aSelectionThatMovesElsewhereDropsTheAccountOfTheLastPick() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    click();
    await(() -> text().contains("Selected floor at"));
    SwingUtilities.invokeAndWait(() -> selection.select("wall"));
    assertFalse(text().contains("Selected floor at"), text());
  }

  @Test
  void theKeyboardPicksTheCellAtTheCameraTargetAndSaysWhenThereIsNone() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    await(() -> made.get(0).design().tilesHeld() > 0);
    SwingUtilities.invokeAndWait(scene::selectAtTarget);
    assertEquals("floor", selection.current());
    assertEquals(List.of("floor"), revealed);

    look(10330.5, 70.5, 5190.5);
    SwingUtilities.invokeAndWait(scene::selectAtTarget);
    assertTrue(text().contains("No cell at the camera target."), text());
    assertEquals("floor", selection.current());
  }

  @Test
  void aHiddenDesignIsNotPickedAndShowingItAgainBringsPickingBack() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    await(() -> made.get(0).design().tilesHeld() > 0);
    SwingUtilities.invokeAndWait(scene::toggleDesign);
    assertTrue(text().contains("Hiding the design."), text());
    click();
    flush();
    assertNull(selection.current());

    SwingUtilities.invokeAndWait(scene::toggleDesign);
    assertFalse(text().contains("Hiding the design."), text());
    click();
    await(() -> "floor".equals(selection.current()));

    SwingUtilities.invokeAndWait(scene::toggleWorld);
    assertTrue(text().contains("Hiding the world."), text());
    assertTrue(made.get(0).meshes().isEmpty());
  }

  @Test
  void anEmptyViewOfShownLayersSaysHowToGetBackToTheSite() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    await(() -> made.get(0).design().tilesHeld() > 0 && !made.get(0).worldProgress().loading());
    // Both layers are shown and loaded, so a view with nothing in it has only left the site.
    SwingUtilities.invokeAndWait(scene::toggleDesign);
    SwingUtilities.invokeAndWait(scene::toggleDesign);
    assertTrue(text().contains("No cells in view"), text());
    assertTrue(text().contains("Reset the camera to return to the site."), text());
    assertFalse(text().contains("No cells visible"), text());
    var moved = new Camera[2];
    SwingUtilities.invokeAndWait(() -> {
      moved[0] = pane.camera();
      var reset = button(pane, "Reset camera");
      assertEquals("camera.reset", reset.getClientProperty("studio.actionId"));
      reset.doClick(0);
      moved[1] = pane.camera();
    });
    assertNotEquals(moved[0], moved[1], "the button moves the camera back to where it starts");
  }

  private static javax.swing.JButton button(Component component, String text) {
    if (component instanceof javax.swing.JButton button && text.equals(button.getText()))
      return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = button(child, text);
        if (found != null) return found;
      }
    return null;
  }

  @Test
  void theReadoutDoesNotRepeatCellFreshnessOrClaimCellsArePreparing() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    await(() -> !made.get(0).designMeshes().isEmpty());
    assertFalse(text().contains("stale"), text());

    // The old tiles keep drawing; the cell freshness caption is separate from the readout.
    stale.set(true);
    state.set(LanguageServer.State.PAUSED);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertFalse(text().contains("last checked design"), text());
    assertFalse(made.get(0).designMeshes().isEmpty());

    compile.set(Optional.empty());
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertFalse(text().contains("preparing"), text());
    assertTrue(made.get(0).designMeshes().isEmpty());
  }

  @Test
  void aNewCompileFromTheServiceAsksForTheDesignAgain() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    await(() -> !made.get(0).designMeshes().isEmpty());
    var other = "d".repeat(64);
    channel.retained = other;
    compile.set(Optional.of(other));
    SwingUtilities.invokeAndWait(scene::reconcile);
    await(() -> channel.designCompiles().contains(other));
    assertEquals(Optional.of(other), made.get(0).compile());
  }

  @Test
  void aCompileWithNoDesignShowsWhyInTheReadout() throws Exception {
    channel.retained = null;
    start(false);
    look(10302.5, 70.5, 5180.5);
    // This site has no extension, so there are no drawing tools to send the builder to.
    await(() -> text().contains("Add an element to a design file to see its cells."));
    assertFalse(text().contains("Draw with the tools"), text());
    assertFalse(text().contains("Tiles:"), "it is a state, not a failure: " + text());

    SwingUtilities.invokeAndWait(() ->
        pane.designFacts(
            org.assemblyengine.studio.lsp.DesignState.Facts.empty().withDrawingTools(true)));
    await(() -> text().contains("Draw with the tools on the left."));
    assertFalse(text().contains("Add an element"), text());
  }

  // ---- fixtures ----

  private void start() throws Exception {
    start(true);
  }

  private void start(boolean cellsToo) throws Exception {
    var site = temp.resolve("site");
    Files.createDirectories(site.resolve(".ae/scene/tiles"));
    Files.createDirectories(site.resolve(".ae/snapshots"));
    var tile = ROOT.resolve("demo/serve/scene/.ae/scene/tiles/" + TILE_KEY + ".json");
    Files.copy(tile, site.resolve(".ae/scene/tiles/" + TILE_KEY + ".json"));
    Files.copy(tile, site.resolve(".ae/scene/tiles/" + DESIGN_TILE_KEY + ".json"));
    Files.writeString(site.resolve(".ae/snapshots/" + SNAPSHOT + ".json"), HEAD);
    channel.site = site;
    var archives = new AssetArchiveStore(temp.resolve("config/archive.txt"));
    archives.save(ARCHIVE);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var switching = new SwitchingScene(null);
      pane = new View3dPane(switching, text -> {});
      pane.setSize(800, 520);
      scene =
          new LocalScene(
              site,
              lsp,
              archives,
              pane,
              switching,
              (root, file, snapshot) -> {
                var streamer =
                    new TileStreamer(
                        new SceneClient(channel),
                        TileStreamer.Config.scene(root, file.map(Path::toString), snapshot));
                made.add(streamer);
                return streamer;
              },
              20);
      scene.bindSelection(selection, revealed::add);
    });
    await(() -> !made.isEmpty());
    // The cells are read for the tiles the camera sees, which start at the snapshot's area.
    if (cellsToo) await(() -> made.get(0).design().tilesHeld() > 0);
  }

  // Cell-pick expectations use a fixed angle, independent of automatic site framing.
  private void look(double x, double y, double z) throws Exception {
    SwingUtilities.invokeAndWait(() ->
        pane.moveTo(new Camera(x, y, z, PICK_POSE.yaw(), PICK_POSE.pitch(), PICK_POSE.distance())));
    flush();
  }

  private void click() throws Exception {
    SwingUtilities.invokeAndWait(() -> pane.click(400, 260));
  }

  private String text() throws Exception {
    var texts = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> collect(pane, texts));
    return String.join("   ", texts);
  }

  private static void collect(Component component, List<String> texts) {
    if (component instanceof JLabel label && label.getText() != null) texts.add(label.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, texts);
  }

  private static boolean onEventThread(java.util.function.BooleanSupplier check) throws Exception {
    var result = new boolean[1];
    SwingUtilities.invokeAndWait(() -> result[0] = check.getAsBoolean());
    return result[0];
  }

  private static void flush() throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
  }

  @FunctionalInterface
  private interface Condition {
    boolean holds() throws Exception;
  }

  private static void await(Condition condition) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!condition.holds()) {
      flush();
      if (System.nanoTime() > deadline) throw new AssertionError("The condition never held.");
      Thread.sleep(10);
    }
  }

  private LanguageServer server() {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> state.get();
                  case "context" ->
                      Optional.of(
                          new LanguageContext(
                              1, new LanguageContext.Input(SNAPSHOT, "client"), null));
                  case "elementsSnapshot" -> compile.get();
                  case "elements" ->
                      channel.retained == null
                          ? List.of()
                          : List.of(
                              element("floor", 10300, 10304),
                              element("road", 10310, 10311),
                              element("wall", 10310, 10311),
                              element("yard", 10310, 10311),
                              element("annex", 10320, 10320));
                  case "diagnostics" -> List.of();
                  case "elementsStale" -> stale.get();
                  case "designCurrent" -> !stale.get();
                  case "checkingDesign" -> state.get() == LanguageServer.State.READY && stale.get();
                  case "onChange" -> (Runnable) () -> {};
                  case "close" -> null;
                  default -> throw new UnsupportedOperationException(method.getName());
                });
  }

  private static LanguageServer.Element element(String name, int minX, int maxX) {
    return new LanguageServer.Element(
        name,
        "box",
        "core",
        "design.ae",
        0,
        1,
        new LanguageServer.Box(minX, 70, 5180, maxX, 70, 5180));
  }

  /// A stand-in for `ae serve` that answers each tile request with one tile of the real file, the
  /// first of the region, and each design cells request with hand-written runs.
  private static final class Channel implements ServeChannel {
    // The cells: a floor of five, a conflict of three elements, and a cell held out.
    private static final List<String> RUNS =
        List.of(
            "{\"block\":\"minecraft:stone\",\"held\":false,\"in_place\":false,\"length\":5,"
                + "\"owner\":\"floor\",\"properties\":{},\"role\":\"write\","
                + "\"x\":10300,\"y\":70,\"z\":5180}",
            "{\"elements\":[\"road\",\"wall\",\"yard\"],\"length\":2,\"role\":\"conflict\","
                + "\"x\":10310,\"y\":70,\"z\":5180}",
            "{\"block\":\"minecraft:stone\",\"held\":true,\"in_place\":false,\"length\":1,"
                + "\"owner\":\"annex\",\"properties\":{},\"role\":\"write\","
                + "\"x\":10320,\"y\":70,\"z\":5180}");

    volatile Path site;
    volatile String retained = COMPILE;
    private final List<Map<String, Object>> tiles = Collections.synchronizedList(new ArrayList<>());
    private final List<Map<String, Object>> cells = Collections.synchronizedList(new ArrayList<>());

    int tileRequests() {
      return tiles.size();
    }

    int cellRequests() {
      return cells.size();
    }

    List<String> designCompiles() {
      synchronized (tiles) {
        return tiles.stream()
            .filter(p -> Json.array(p.get("layers")).contains("design"))
            .map(p -> (String) p.get("compile"))
            .toList();
      }
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      var refusal = refusal(params);
      if (method.equals("ae/scene/designCells")) {
        cells.add(params);
        if (refusal != null) return CompletableFuture.failedFuture(refusal);
        return CompletableFuture.completedFuture(cellsResult(params));
      }
      tiles.add(params);
      boolean design = Json.array(params.get("layers")).contains("design");
      if (design && refusal != null) return CompletableFuture.failedFuture(refusal);
      return CompletableFuture.completedFuture(tilesResult(params, design));
    }

    private org.assemblyengine.studio.lsp.ServeRefusal refusal(Map<String, Object> params) {
      boolean design =
          params.containsKey("layers") ? Json.array(params.get("layers")).contains("design") : true;
      if (!design) return null;
      if (retained == null)
        return new org.assemblyengine.studio.lsp.ServeRefusal(
            -32602,
            "Invalid params",
            Map.of("finding", Map.of("cause", "no_design", "code", "AE7006", "message", "None.")));
      if (!retained.equals(params.get("compile")))
        return new org.assemblyengine.studio.lsp.ServeRefusal(-32801, "Content modified", Map.of());
      return null;
    }

    private Object cellsResult(Map<String, Object> params) {
      var region = Json.object(params.get("region"));
      var min = Json.array(region.get("min"));
      var max = Json.array(region.get("max"));
      long x0 = (Long) min.get(0);
      long x1 = (Long) max.get(0);
      long z0 = (Long) min.get(2);
      long z1 = (Long) max.get(2);
      var inside = new ArrayList<String>();
      for (String run : RUNS) {
        long x = Long.parseLong(run.replaceAll(".*\"x\":(\\d+).*", "$1"));
        long z = Long.parseLong(run.replaceAll(".*\"z\":(\\d+).*", "$1"));
        if (x >= x0 && x <= x1 && z >= z0 && z <= z1) inside.add(run);
      }
      String text =
          "{\"region\":{\"max\":"
              + max
              + ",\"min\":"
              + min
              + "},\"runs\":["
              + String.join(",", inside)
              + "]}";
      String path = ".ae/scene/cells/" + digest(text) + ".json";
      try {
        Files.createDirectories(site.resolve(path).getParent());
        Files.writeString(site.resolve(path), text);
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
      var result = new LinkedHashMap<String, Object>();
      result.put("built", true);
      result.put("compile", retained);
      result.put("path", path);
      result.put("runs", (long) inside.size());
      result.put("stale", false);
      result.put("versions", Map.of());
      return result;
    }

    private static String digest(String text) {
      try {
        return HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
      } catch (java.security.NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }

    private static Object tilesResult(Map<String, Object> params, boolean design) {
      var region = Json.object(params.get("region"));
      var min = Json.array(region.get("min"));
      var tile = new LinkedHashMap<String, Object>();
      String key = design ? DESIGN_TILE_KEY : TILE_KEY;
      tile.put("built", true);
      tile.put("detail", params.get("detail"));
      tile.put("key", "sha256:" + key);
      tile.put("layer", design ? "design" : "world");
      tile.put("path", ".ae/scene/tiles/" + key + ".json");
      tile.put("quads", 6L);
      tile.put("tx", Math.floorDiv((Long) min.get(0), 64L));
      tile.put("tz", Math.floorDiv((Long) min.get(2), 64L));
      var result = new LinkedHashMap<String, Object>();
      result.put("assets", ASSETS);
      result.put("compile", design ? params.get("compile") : null);
      result.put("stale", false);
      result.put("tiles", List.of(tile));
      result.put("versions", Map.of());
      return result;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }
}
