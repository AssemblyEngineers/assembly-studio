package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile.Layer;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SceneSource.DesignCells;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TestTiles;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The design layer joined to the workspace: a click on a cell selects its element and shows its
/// source, a selection made anywhere marks its cells, and the readout says what is true of the
/// layer, against a stand-in for `ae serve` that holds hand-written design cells.
class SceneDesignTest {
  private static final Camera PICK_POSE = Camera.initial().orbit(0, Math.toRadians(35));
  private static final int WIDTH = 800;
  private static final int HEIGHT = 520;
  private static final int DESIGN_Y = 70;
  private static final int DESIGN_Z = 5180;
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
    lookForPick(10302.5, 70.5, 5180.5);
    click();
    await(() -> "floor".equals(selection.current()));
    assertEquals(List.of("floor"), revealed);
    assertTrue(text().contains("Selected floor at "), text());
    assertTrue(text().contains("X 10302, Y 70, Z 5180."), text());

    // A cell of a conflict selects the first contender, and the readout names the others.
    lookForPick(10310.5, 70.5, 5180.5);
    click();
    await(() -> "road".equals(selection.current()));
    assertTrue(text().contains("Selected road. It overlaps wall, yard"), text());

    // A cell held out is picked as any other.
    lookForPick(10320.5, 70.5, 5180.5);
    click();
    await(() -> "annex".equals(selection.current()));
    assertTrue(text().contains("This cell is held back from the plan."), text());

    // Empty space away from declarations clears the pick without jumping to source.
    int shown = revealed.size();
    lookForPick(10330.5, 70.5, 5190.5);
    click();
    flush();
    assertNull(selection.current());
    assertEquals(shown, revealed.size());
    assertFalse(text().contains("held back"), "the account of the old pick is cleared");
  }

  @Test
  void addAnnotationByClickUsesTheExistingCellPickAndDoesNotSelectItsElement() throws Exception {
    start();
    lookForPick(10303.0, 70.5, 5180.5);
    Files.writeString(channel.site.resolve("site.ae"), "site = {}\n");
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
        annotations[0].designPicker(scene::annotationDesignPick);
        annotations[0].run("annotations.add-by-click");
      });
      try {
        click();
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(pane.annotationCanvas().isPopoverOpen());
          var note = namedIn(pane, "annotationPopoverNote", JTextArea.class);
          assertNotNull(note);
          note.setText("Check this floor.");
          namedIn(pane, "annotationPopoverSave", javax.swing.JButton.class).doClick(0);
        });
        SwingTestSignals.awaitState(
            () -> !pane.annotationCanvas().isPopoverOpen(), "saved annotation", 5);
        var notes = Annotations.read(channel.site);
        assertEquals(1, notes.size());
        assertEquals(new Annotation.Position(10303, 70, 5180), notes.getFirst().at().orElseThrow());
        assertEquals(Optional.of("floor"), notes.getFirst().element());
        assertTrue(revealed.isEmpty(), "the add mode consumes the pick before element selection");
        // Hide the saved pin so clicking the same cell reaches normal element selection.
        SwingUtilities.invokeAndWait(() -> pins.setVisible(false));
        click();
        await(() -> "floor".equals(selection.current()));
      } finally {
        SwingUtilities.invokeAndWait(annotations[0]::close);
      }
    }
  }

  private static <T> T namedIn(java.awt.Component root, String name, Class<T> type) {
    if (type.isInstance(root) && name.equals(root.getName())) return type.cast(root);
    if (root instanceof java.awt.Container container) {
      for (var child : container.getComponents()) {
        var found = namedIn(child, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void aSelectionFromAnySurfaceMarksItsCellsWithoutAskingForTilesAgain() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    await(() -> made.get(0).design().tilesHeld() > 0);
    // The move's own requests must all be made before the count is taken, or a late batch for
    // the move would be counted against the highlight.
    await(() -> onEventThread(() -> !PreviewTestHooks.drivePending(scene)) && made.get(0).idle());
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
    await(() -> onEventThread(() -> !PreviewTestHooks.drivePending(scene)));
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
      pendingWhenPauseEnded[0] = PreviewTestHooks.drivePending(scene);
    });
    assertTrue(pendingWhenPauseEnded[0], "the move's requests are still to come");
    await(() -> onEventThread(() -> !PreviewTestHooks.drivePending(scene)));
  }

  @Test
  void aSelectionThatMovesElsewhereDropsTheAccountOfTheLastPick() throws Exception {
    start();
    lookForPick(10302.5, 70.5, 5180.5);
    click();
    await(() -> text().contains("Selected floor at"));
    SwingUtilities.invokeAndWait(() -> selection.select("wall"));
    assertFalse(text().contains("Selected floor at"), text());
  }

  @Test
  void theKeyboardPicksTheCellAtTheCameraTargetAndSaysWhenThereIsNone() throws Exception {
    start();
    lookForPick(10302.5, 70.5, 5180.5);
    SwingUtilities.invokeAndWait(scene::selectAtTarget);
    assertEquals("floor", selection.current());
    assertEquals(List.of("floor"), revealed);

    lookForPick(10330.5, 70.5, 5190.5);
    SwingUtilities.invokeAndWait(scene::selectAtTarget);
    assertTrue(text().contains("No cell at the camera target."), text());
    assertEquals("floor", selection.current());
  }

  @Test
  void aHiddenDesignIsNotPickedAndShowingItAgainBringsPickingBack() throws Exception {
    start();
    lookForPick(10302.5, 70.5, 5180.5);
    int designPixel = centerPixel();
    SwingUtilities.invokeAndWait(scene::toggleDesign);
    assertTrue(text().contains("Hiding the design."), text());
    await(() -> centerPixel() != designPixel);
    click();
    flush();
    assertNull(selection.current());

    SwingUtilities.invokeAndWait(scene::toggleDesign);
    assertFalse(text().contains("Hiding the design."), text());
    await(() -> centerPixel() == designPixel);
    click();
    await(() -> "floor".equals(selection.current()));

    SwingUtilities.invokeAndWait(scene::toggleWorld);
    assertTrue(text().contains("Hiding the world."), text());
    assertTrue(made.get(0).meshes().isEmpty());
  }

  @Test
  void theMouseAndKeyboardLeaveTheSelectionUntilTheCameraMoveIsDrawn() throws Exception {
    start();
    look(10302.5, 70.5, 5180.5);
    SwingUtilities.invokeAndWait(() -> selection.select("annex"));
    click();
    SwingUtilities.invokeAndWait(scene::selectAtTarget);
    assertEquals("annex", selection.current(), "loaded cells are not a published frame");
    assertTrue(revealed.isEmpty());

    lookForPick(10302.5, 70.5, 5180.5);
    SwingUtilities.invokeAndWait(scene::selectAtTarget);
    assertEquals("floor", selection.current());
    SwingUtilities.invokeAndWait(() -> pane.updating(true));
    look(10310.5, 70.5, 5180.5);
    click();
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(pane.canPickSceneCells());
      assertTrue(scene.selectAtTargetUnavailable() != null);
      scene.selectAtTarget();
    });
    assertEquals("floor", selection.current());
    assertEquals(List.of("floor"), revealed);
    assertTrue(text().contains("Selected floor at"), text());

    SwingUtilities.invokeAndWait(() -> pane.updating(false));
    awaitPickFrame();
    SwingUtilities.invokeAndWait(scene::selectAtTarget);
    assertEquals("road", selection.current());
    assertEquals(List.of("floor", "road"), revealed);
  }

  @Test
  void tilesFromAReplacementCompileCannotClearSelectionBeforeItsCellsArrive() throws Exception {
    start();
    lookForPick(10302.5, 70.5, 5180.5);
    click();
    assertEquals("floor", selection.current());

    var cellsReady = new CompletableFuture<Void>();
    channel.cellsReady = cellsReady;
    try {
      var replacement = "d".repeat(64);
      channel.retained = replacement;
      compile.set(Optional.of(replacement));
      SwingUtilities.invokeAndWait(scene::reconcile);
      var streamer = made.getFirst();
      await(() ->
          streamer.design().holdsOlderCells() && streamer.designCells() == DesignCells.CURRENT);
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      click();
      SwingUtilities.invokeAndWait(scene::selectAtTarget);
      assertEquals("floor", selection.current());
      assertEquals(List.of("floor"), revealed);
      assertTrue(text().contains("Selected floor at"), text());
    } finally {
      cellsReady.complete(null);
    }

    awaitPickFrame();
    lookForPick(10310.5, 70.5, 5180.5);
    click();
    assertEquals("road", selection.current());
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
    Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.writeString(site.resolve(".ae/snapshots/" + SNAPSHOT + ".json"), HEAD);
    channel.site = site;
    var archives = new AssetArchiveStore(temp.resolve("config/archive.txt"));
    archives.save(TestTiles.conformanceArchive());
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var switching = new SwitchingScene(null);
      pane = new View3dPane(switching, text -> {});
      pane.setSize(WIDTH, HEIGHT);
      scene =
          PreviewTestHooks.localScene(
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
      View3dPaneTest.layoutAfresh(pane);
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
    SwingUtilities.invokeAndWait(() -> pane.click(WIDTH / 2, HEIGHT / 2));
  }

  private void lookForPick(double x, double y, double z) throws Exception {
    look(x, y, z);
    awaitPickFrame();
  }

  private void awaitPickFrame() throws Exception {
    // Camera motion schedules tile requests on Swing. Let that turn and its requests settle
    // before looking for the renderer's published pixels at the requested pose.
    await(
        () -> onEventThread(() -> !PreviewTestHooks.drivePending(scene)) && made.getFirst().idle());
    assertFalse(made.getFirst().designMeshes().isEmpty(), "the fixture supplies drawable cells");
    View3dPaneTest.awaitCurrentSceneFrame(pane);
  }

  private int centerPixel() throws Exception {
    return View3dPaneTest.paint(pane).getRGB(WIDTH / 2, HEIGHT / 2);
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

  /// The cells and their painted faces share these runs, including the floor across a tile edge.
  private record DesignRun(int x, int length, List<String> elements, boolean held) {
    int mark() {
      return elements.size() > 1 ? 5 : held ? 3 : 1;
    }

    Map<String, Object> cells() {
      var run = new LinkedHashMap<String, Object>();
      run.put("x", x);
      run.put("y", DESIGN_Y);
      run.put("z", DESIGN_Z);
      run.put("length", length);
      if (elements.size() > 1) {
        run.put("role", "conflict");
        run.put("elements", elements);
      } else {
        run.put("role", "write");
        run.put("owner", elements.getFirst());
        run.put("block", "minecraft:stone");
        run.put("properties", Map.of());
        run.put("held", held);
        run.put("in_place", false);
      }
      return run;
    }

    IntStream columns() {
      return IntStream.range(x, x + length);
    }
  }

  /// Serves a ground surface and the design's top faces through the same files the Engine sends.
  private static final class Channel implements ServeChannel {
    private static final int TILE_SIZE = 64;
    private static final int TILE_Z = Math.floorDiv(DESIGN_Z, TILE_SIZE);
    private static final List<DesignRun> RUNS =
        List.of(
            new DesignRun(10300, 5, List.of("floor"), false),
            new DesignRun(10310, 2, List.of("road", "wall", "yard"), false),
            new DesignRun(10320, 1, List.of("annex"), true));

    volatile Path site;
    volatile String retained = COMPILE;
    volatile CompletableFuture<Void> cellsReady = CompletableFuture.completedFuture(null);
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
        return cellsReady.thenApply(ignored -> cellsResult(params));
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
      String checked = retained;
      if (checked == null)
        return new org.assemblyengine.studio.lsp.ServeRefusal(
            -32602,
            "Invalid params",
            Map.of("finding", Map.of("cause", "no_design", "code", "AE7006", "message", "None.")));
      if (!checked.equals(params.get("compile")))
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
      var inside = new ArrayList<Map<String, Object>>();
      if (z0 <= DESIGN_Z && z1 >= DESIGN_Z)
        for (var run : RUNS) {
          int from = (int) Math.max(run.x(), x0);
          int until = (int) Math.min(run.x() + run.length(), x1 + 1);
          if (from < until)
            inside.add(new DesignRun(from, until - from, run.elements(), run.held()).cells());
        }
      var path = TestTiles.writeCells(site, Json.encode(Map.of("region", region, "runs", inside)));
      var result = new LinkedHashMap<String, Object>();
      result.put("built", true);
      result.put("compile", params.get("compile"));
      result.put("path", path);
      result.put("runs", (long) inside.size());
      result.put("stale", false);
      result.put("versions", Map.of());
      return result;
    }

    private Object tilesResult(Map<String, Object> params, boolean design) {
      var region = Json.object(params.get("region"));
      var min = Json.array(region.get("min"));
      var max = Json.array(region.get("max"));
      var layer = design ? Layer.DESIGN : Layer.WORLD;
      int detail = Math.toIntExact((long) params.get("detail"));
      var tiles = new ArrayList<Map<String, Object>>();
      if ((long) min.get(2) <= (long) TILE_Z * TILE_SIZE
          && (long) max.get(2) >= (long) TILE_Z * TILE_SIZE) {
        int first = Math.floorDiv(RUNS.getFirst().x(), TILE_SIZE);
        int last = Math.floorDiv(RUNS.getLast().x(), TILE_SIZE);
        for (int tx = first; tx <= last; tx++) {
          long x = (long) tx * TILE_SIZE;
          if ((long) min.get(0) <= x && (long) max.get(0) >= x) tiles.add(tile(layer, detail, tx));
        }
      }
      var result = new LinkedHashMap<String, Object>();
      result.put("assets", TestTiles.CONFORMANCE_ASSETS);
      result.put("compile", design ? params.get("compile") : null);
      result.put("stale", false);
      result.put("tiles", tiles);
      result.put("versions", Map.of());
      return result;
    }

    private Map<String, Object> tile(Layer layer, int detail, int tx) {
      var faces = layer == Layer.DESIGN ? designFaces(tx) : List.of(groundFace(tx));
      // The design is drawn as plain blocks, so only its own block tells it from the ground.
      var texture = layer == Layer.DESIGN ? "minecraft:block/oak_planks" : "minecraft:block/stone";
      var path =
          TestTiles.write(
              site,
              TestTiles.json(
                  layer.word(),
                  TestTiles.CONFORMANCE_ASSETS,
                  detail,
                  tx,
                  TILE_Z,
                  List.of(texture),
                  faces));
      return Map.of(
          "built",
          true,
          "detail",
          (long) detail,
          "key",
          "sha256:" + Path.of(path).getFileName().toString().replace(".json", ""),
          "layer",
          layer.word(),
          "path",
          path,
          "quads",
          (long) faces.size(),
          "tx",
          (long) tx,
          "tz",
          (long) TILE_Z);
    }

    private static List<TestTiles.Quad> designFaces(int tx) {
      int x0 = tx * TILE_SIZE;
      int z = DESIGN_Z * VertexLayout.UNITS;
      return RUNS.stream()
          .flatMap(run ->
              run.columns()
                  .filter(x -> x >= x0 && x < x0 + TILE_SIZE)
                  .mapToObj(x ->
                      TestTiles.flat(
                          run.mark(),
                          0,
                          0,
                          -1,
                          x * VertexLayout.UNITS,
                          (DESIGN_Y + 1) * VertexLayout.UNITS,
                          z,
                          VertexLayout.UNITS)))
          .toList();
    }

    private static TestTiles.Quad groundFace(int tx) {
      return TestTiles.flat(
          0,
          0,
          0,
          -1,
          tx * VertexLayout.TILE_UNITS,
          (DESIGN_Y - 1) * VertexLayout.UNITS,
          TILE_Z * VertexLayout.TILE_UNITS,
          TILE_SIZE * VertexLayout.UNITS);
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
