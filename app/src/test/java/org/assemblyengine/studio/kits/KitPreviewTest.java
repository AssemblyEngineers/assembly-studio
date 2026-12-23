package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.view3d.KitPreviewCanvas;
import org.assemblyengine.studio.view3d.KitPreviewFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The blocks of a kit's preview: what the engine says of how they connect, and what the preview
/// shows while it says nothing.
class KitPreviewTest {
  private static final String KIT =
      "stone=s wood=w\n[wall]\nleft |s.| right\nleft |.w| right\n[post]\n|s|\n";
  private static final String AS_WRITTEN = "so they’re drawn as written.";

  @TempDir Path temporary;

  private static EngineKits.Block connected(String name) {
    return new EngineKits.Block("fake:" + name, Map.of("joined", "true"));
  }

  @Test
  void theEnginesBlocksStandForTheCellsItWasAskedAbout() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var grids = grids(engine);
    var states = states(engine, new AtomicInteger());
    follow(states, question(grids, 0));
    assertEquals(connected("stone"), block(states, "wall", 0, "stone"));
    assertNull(block(states, "wall", 1, ""));

    engine.hold();
    var painted = paint(grids, 0, 1, "wood");
    follow(states, new KitStates.Question(KIT, true, painted, 0));
    assertNull(block(states, "wall", 1, "wood"), "a cell painted since the answer is as written");
    assertEquals(connected("stone"), block(states, "wall", 0, "stone"), "the others stay");

    engine.release();
    flush();
    assertEquals(connected("wood"), block(states, "wall", 1, "wood"));
    var asked = (String) engine.sections().getLast().get("text");
    assertTrue(asked.contains("|sw|"), "the engine is asked about the painting: " + asked);
    assertTrue(engine.saves().isEmpty());
  }

  @Test
  void anEngineWithoutTheRequestIsAskedOncePerConnection() throws Exception {
    var engine = new FakeKitEngine();
    var grids = grids(engine);
    var states = states(engine, new AtomicInteger());
    follow(states, question(grids, 0));
    assertNull(block(states, "wall", 0, "stone"));
    assertEquals("This engine can’t say how blocks connect, " + AS_WRITTEN, note(states));

    follow(states, question(grids, 1));
    onEdt(() -> {
      states.retry();
      return null;
    });
    assertEquals(1, engine.sections().size());
    assertNotNull(note(states));

    engine.connects();
    onEdt(() -> {
      engine.state(LanguageServer.State.STOPPED);
      states.retry();
      engine.state(LanguageServer.State.READY);
      states.retry();
      return null;
    });
    flush();
    assertEquals(2, engine.sections().size(), "another engine may know the request");
    assertNull(note(states));
    assertEquals(connected("stone"), block(states, "post", 0, "stone"));
  }

  @Test
  void aRefusalIsSaidAndTheBlocksStayAsWritten() throws Exception {
    var engine = new FakeKitEngine();
    engine.refuseSections(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
    var states = states(engine, new AtomicInteger());
    follow(states, question(grids(engine), 0));
    assertNull(block(states, "wall", 0, "stone"));
    assertEquals(
        "The engine couldn’t work out how these blocks connect, " + AS_WRITTEN, note(states));
  }

  @Test
  void anAnswerForASectionNoLongerShownLeadsToTheOneThatIs() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var grids = grids(engine);
    var states = states(engine, new AtomicInteger());
    engine.hold();
    follow(states, question(grids, 0));
    follow(states, question(grids, 1));
    assertEquals(1, engine.sections().size(), "one question is out at a time");
    engine.release();
    flush();
    assertEquals(
        List.of("wall", "post"),
        engine.sections().stream().map(params -> params.get("section")).toList());
    assertEquals(connected("stone"), block(states, "post", 0, "stone"));
    assertNull(block(states, "wall", 0, "stone"));
  }

  @Test
  void anAnswerForAClosedKitTellsNobody() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var told = new AtomicInteger();
    var grids = grids(engine);
    var states = states(engine, told);
    engine.hold();
    follow(states, question(grids, 0));
    onEdt(() -> {
      states.stop();
      return null;
    });
    int before = told.get();
    engine.release();
    flush();
    assertEquals(before, told.get());
    assertNull(block(states, "wall", 0, "stone"));
  }

  @Test
  void aRestartedEngineIsAskedAgain() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var grids = grids(engine);
    var states = states(engine, new AtomicInteger());
    engine.hold();
    follow(states, question(grids, 0));
    engine.state(LanguageServer.State.STOPPED);
    engine.state(LanguageServer.State.READY);
    engine.release();
    flush();
    assertEquals(2, engine.sections().size());
    assertEquals(connected("stone"), block(states, "wall", 0, "stone"));
  }

  @Test
  void aBlockAsTheKitWritesItKeepsItsProperties() {
    assertEquals(
        new EngineKits.Block("minecraft:lantern", Map.of("hanging", "false")),
        EngineKits.Block.written("minecraft:lantern[hanging=false]"));
    assertEquals(
        new EngineKits.Block("minecraft:stone", Map.of()),
        EngineKits.Block.written("minecraft:stone"));
  }

  @Test
  void theNoteNamesTheBlocksWithNoModelAndTheMissingAnswer() throws Exception {
    var engine = new FakeKitEngine();
    var editor = editor(engine);
    var scene = new KitPreviewFixtures.Scene(null);
    onEdt(() -> {
      editor.previewWith(scene, () -> null, engine.server(), Runnable::run);
      return null;
    });
    flush();
    assertEquals("Paint colors: no block textures yet.", note(editor));
    var unknown = "This engine can’t say how blocks connect, " + AS_WRITTEN;

    onEdt(() -> {
      scene.textures(KitPreviewFixtures.archive(temporary));
      return null;
    });
    flush();
    flush();
    assertEquals(
        "Studio has no model for fake:stone and fake:wood, so they show their paint colors.\n"
            + unknown,
        note(editor));
  }

  @Test
  void paintingChangesThePreviewWithoutASave() throws Exception {
    var engine = new FakeKitEngine();
    var editor = editor(engine);
    var file = temporary.resolve("kit.aekit");
    onEdt(() -> {
      editor.previewWith(
          new KitPreviewFixtures.Scene(null), () -> null, engine.server(), Runnable::run);
      return null;
    });
    flush();
    int before = quads(editor);
    onEdt(() -> {
      editor.moveTo(1, 0);
      editor.chooseFill("stone");
      editor.paintCell();
      return null;
    });
    flush();
    assertTrue(quads(editor) > before, before + " then " + quads(editor));
    assertEquals(KIT, Files.readString(file));
    assertTrue(engine.saves().isEmpty());
  }

  @Test
  void closingTheEditorWhileABuildRunsShowsNothingAndLetsGoOfTheScene() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var editor = editor(engine);
    var scene = new KitPreviewFixtures.Scene(null);
    var builds = new Held();
    engine.hold();
    onEdt(() -> {
      editor.previewWith(scene, () -> null, engine.server(), builds);
      return null;
    });
    var canvas = canvas(editor);
    assertEquals(1, scene.listening());
    assertFalse(builds.tasks.isEmpty());
    onEdt(() -> {
      editor.releaseFormat();
      return null;
    });
    builds.run();
    engine.release();
    flush();
    assertTrue(canvas.designMeshes().isEmpty());
    assertEquals(0, scene.listening());
    assertTrue(builds.tasks.isEmpty(), "a closed preview asks for no more builds");
  }

  @Test
  void aGraphicsFailureGoesBackToTheFlatDrawing() throws Exception {
    var engine = new FakeKitEngine();
    var editor = editor(engine);
    var scene = new KitPreviewFixtures.Scene(null);
    onEdt(() -> {
      editor.previewWith(scene, () -> null, engine.server(), Runnable::run);
      assertTrue(editor.orbits());
      KitPreviewFixtures.failGraphics(named(editor, "kitPreviewCanvas"));
      assertFalse(editor.orbits());
      assertNotNull(named(editor, "kitPreview"));
      assertNull(named(editor, "kitPreviewCanvas"));
      editor.chooseFill("wood");
      editor.paintCell();
      return null;
    });
    assertEquals(
        "Studio can’t draw 3D here, so this is a flat drawing in paint colors.", note(editor));
    assertEquals(0, scene.listening());
  }

  @Test
  void aKitWithNoBlocksKeepsTheFlatDrawingAndSaysSo() throws Exception {
    var file = temporary.resolve("kit.testkit");
    Files.writeString(file, "any");
    var format =
        new Contributions.KitFormat() {
          @Override
          public String extension() {
            return "testkit";
          }

          @Override
          public Contributions.Kit read(String text) {
            return new Contributions.Kit(
                List.of(new Contributions.Fill("deck", "Deck", "cad-role-1")),
                List.of(new Contributions.Section("span", 1, 1, 2, List.of("deck"))));
          }

          @Override
          public String write(String original, Contributions.Kit kit) {
            return original;
          }
        };
    var document = StudioDocument.openInSite(temporary, Path.of("kit.testkit"));
    var engine = new FakeKitEngine();
    var editor =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var opened = new KitEditor(document, "kit.testkit", format);
          opened.previewWith(new KitPreviewFixtures.Scene(null), () -> null, engine.server());
          return opened;
        });
    onEdt(() -> {
      assertFalse(editor.orbits());
      assertNotNull(named(editor, "kitPreview"));
      return null;
    });
    assertEquals(
        "This kit’s format gives no blocks, so this is a flat drawing in its fill colors.",
        note(editor));
    assertTrue(engine.sections().isEmpty());
  }

  // ---- helpers ----

  /// Keeps the builds until [#run].
  private static final class Held implements Executor {
    final Queue<Runnable> tasks = new ArrayDeque<>();

    @Override
    public synchronized void execute(Runnable task) {
      tasks.add(task);
    }

    synchronized void run() {
      while (!tasks.isEmpty()) tasks.remove().run();
    }
  }

  private StudioDocument document() throws IOException {
    Files.writeString(temporary.resolve("kit.aekit"), KIT);
    return StudioDocument.openInSite(temporary, Path.of("kit.aekit"));
  }

  private EngineKits.Grids grids(FakeKitEngine engine) throws Exception {
    var kits = new EngineKits(engine.server());
    return (EngineKits.Grids) onEdt(() -> kits.read(KIT)).get(10, TimeUnit.SECONDS);
  }

  private KitEditor editor(FakeKitEngine engine) throws Exception {
    var document = document();
    var grids = grids(engine);
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      return new KitEditor(document, "kit.aekit", grids, new EngineKits(engine.server()));
    });
  }

  private static KitStates states(FakeKitEngine engine, AtomicInteger told) {
    return new KitStates(engine.server(), new EngineKits(engine.server()), told::incrementAndGet);
  }

  private static KitStates.Question question(EngineKits.Grids grids, int section) {
    return new KitStates.Question(KIT, false, grids, section);
  }

  private static EngineKits.Grids paint(
      EngineKits.Grids grids, int section, int cell, String paint) {
    var sections = new java.util.ArrayList<>(grids.kit().sections());
    var shown = sections.get(section);
    var cells = new java.util.ArrayList<>(shown.cells());
    cells.set(cell, paint);
    sections.set(
        section,
        new Contributions.Section(shown.name(), shown.width(), shown.height(), shown.bay(), cells));
    return new EngineKits.Grids(
        new Contributions.Kit(grids.kit().fills(), sections), grids.details());
  }

  private static void follow(KitStates states, KitStates.Question question) throws Exception {
    onEdt(() -> {
      states.follow(question);
      return null;
    });
    flush();
  }

  private static EngineKits.Block block(KitStates states, String section, int at, String paint)
      throws Exception {
    return onEdt(() -> states.block(section, at, paint));
  }

  private static String note(KitStates states) throws Exception {
    return onEdt(states::note);
  }

  private static String note(KitEditor editor) throws Exception {
    return onEdt(() -> ((Prose) named(editor, "kitPreviewNote")).getText());
  }

  /// Lets every reply and every finished build that is on its way reach the event thread.
  private static void flush() throws Exception {
    for (int i = 0; i < 4; i++) SwingUtilities.invokeAndWait(() -> {});
  }

  private static KitPreviewCanvas canvas(KitEditor editor) throws Exception {
    return onEdt(() -> (KitPreviewCanvas) named(editor, "kitPreviewCanvas"));
  }

  private static int quads(KitEditor editor) throws Exception {
    return canvas(editor).designMeshes().stream().mapToInt(mesh -> mesh.quadCount()).sum();
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }
}
