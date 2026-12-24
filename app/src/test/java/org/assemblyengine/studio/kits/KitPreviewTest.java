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
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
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

  // Uneven on purpose, so that a cell drawn in another place doesn't pass for itself.
  private static final String SHAPE =
      "stone=s wood=w ~tie=t\n[wall]\nleft |s.t| right\nleft |w..| right\n";

  @TempDir Path temporary;

  // The text behind the grid last made.
  private TextGrid grid;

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

    int asked = engine.sections().size();
    var painted = paint(grids, 0, 1, "wood");
    follow(states, new KitStates.Question(KIT, true, painted, 0));
    assertNull(block(states, "wall", 1, "wood"), "a cell painted since the answer is as written");
    assertEquals(connected("stone"), block(states, "wall", 0, "stone"), "the others stay");
    assertEquals(asked, engine.sections().size(), "asked once the text holds the painting");

    var text = KIT.replace("|s.|", "|sw|");
    follow(states, new KitStates.Question(text, false, painted, 0));
    assertEquals(connected("wood"), block(states, "wall", 1, "wood"));
    assertEquals(text, engine.sections().getLast().get("text"));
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
  void anEngineThatCannotSayDoesNotKeepTheAnswerOfOneThatCould() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var states = states(engine, new AtomicInteger());
    follow(states, question(grids(engine), 0));
    engine.refuseSections(new ServeRefusal(-32601, "Method not found", Map.of()));
    onEdt(() -> {
      engine.state(LanguageServer.State.STOPPED);
      states.retry();
      engine.state(LanguageServer.State.READY);
      states.retry();
      return null;
    });
    flush();
    assertNull(block(states, "wall", 0, "stone"));
    assertEquals("This engine can’t say how blocks connect, " + AS_WRITTEN, note(states));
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
  void aReplyOfTheWrongSizeIsNotTaken() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.answerShort();
    var states = states(engine, new AtomicInteger());
    follow(states, question(grids(engine), 0));
    assertNull(block(states, "wall", 0, "stone"));
    assertEquals(
        "The engine couldn’t work out how these blocks connect, " + AS_WRITTEN, note(states));
  }

  @Test
  void aCompileNamedBeforeTheOneThatAnsweredIsAskedAboutWhenItComesBack() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var states = states(engine, new AtomicInteger());
    engine.compiledWithoutLists("unchosen");
    // Restarted with a snapshot and a block list chosen, it answers from their compile while
    // Studio still names the one before.
    engine.compiledUnheard("chosen");
    follow(states, question(grids(engine), 0));
    assertEquals(connected("stone"), block(states, "wall", 0, "stone"));
    engine.compiled("chosen");
    onEdt(() -> {
      states.retry();
      return null;
    });
    flush();
    assertEquals(1, engine.sections().size());

    // Both cleared, with the design as it was, the first compile has the same name again.
    engine.compiledWithoutLists("unchosen");
    onEdt(() -> {
      states.retry();
      return null;
    });
    flush();
    assertEquals(2, engine.sections().size());
    assertEquals(new EngineKits.Block("fake:stone", Map.of()), block(states, "wall", 0, "stone"));
    assertEquals(
        "No world snapshot and block list are chosen, so blocks are drawn as written.",
        note(states));
  }

  @Test
  void anAnswerFromACompileStudioHasNotHeardOfIsNotAskedForAgain() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var grids = grids(engine);
    var states = states(engine, new AtomicInteger());
    engine.compiledUnheard("compile-2");
    follow(states, question(grids, 0));
    engine.compiled("compile-2");
    onEdt(() -> {
      states.retry();
      return null;
    });
    flush();
    assertEquals(1, engine.sections().size());
    engine.compiled("compile-3");
    onEdt(() -> {
      states.retry();
      return null;
    });
    flush();
    assertEquals(2, engine.sections().size());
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
    follow(states, question(grids, 1));
    assertEquals(1, engine.sections().size(), "a stopped one asks nothing more");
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
      // The whole note is under the pointer, and after it what the renderer said.
      var note = (Prose) named(editor, "kitPreviewNote");
      assertEquals(
          "<html>Studio can’t draw 3D here, so this is a flat drawing in paint colors.<br>no OpenGL"
              + " 4.1 here</html>",
          note.getToolTipText());
      assertEquals("no OpenGL 4.1 here", note.getAccessibleContext().getAccessibleDescription());
      editor.chooseFill("wood");
      editor.paintCell();
      return null;
    });
    assertEquals(
        "Studio can’t draw 3D here, so this is a flat drawing in paint colors.", note(editor));
    assertEquals(0, scene.listening());
  }

  @Test
  void theCellsReachThePreviewWhereAndHowTheKitPaintsThem() throws Exception {
    var engine = new FakeKitEngine();
    engine.bay(12);
    var editor = editor(engine, SHAPE);
    var list = temporary.resolve("blocks.json");
    onEdt(() -> {
      editor.previewWith(
          new KitPreviewFixtures.Scene(null), () -> list, engine.server(), Runnable::run);
      return null;
    });
    flush();
    var bay = bay(editor);
    assertEquals(list, bay.blockList());
    assertEquals(3, bay.width());
    assertEquals(2, bay.height());
    assertEquals(12, bay.length());
    var grids = grids(engine, SHAPE);
    assertEquals(
        List.of(
            cell(grids, 0, 0, "stone", "fake:stone", Map.of()),
            // A brace takes its flat block.
            cell(grids, 2, 0, "tie", "fake:tie_flat", Map.of()),
            cell(grids, 0, 1, "wood", "fake:wood", Map.of())),
        bay.cells());
  }

  @Test
  void theEnginesBlocksAreDrawnOnceItAnswers() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var editor = editor(engine, SHAPE);
    engine.hold();
    onEdt(() -> {
      editor.previewWith(
          new KitPreviewFixtures.Scene(null), () -> null, engine.server(), Runnable::run);
      return null;
    });
    assertEquals(List.of(false, false, false), joined(editor));
    engine.release();
    flush();
    assertEquals(List.of(true, true, true), joined(editor));
    assertEquals("fake:tie", bay(editor).cells().get(1).block());
  }

  @Test
  void thePreviewAsksAgainAsTheEngineMovesOnAndSaysWhatItShows() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.checking();
    var editor = opened(engine, new AtomicReference<>());
    var checking = "The engine is still checking the design, so blocks are drawn as written.";
    assertEquals(checking, unconnected(editor));
    assertEquals(List.of(false, false, false), joined(editor));

    onEdt(() -> {
      engine.compiled("compile-2");
      return null;
    });
    flush();
    assertEquals(List.of(true, true, true), joined(editor));
    assertNull(unconnected(editor));
    assertEquals(2, engine.sections().size());
    onEdt(() -> {
      engine.compiled("compile-2");
      return null;
    });
    flush();
    assertEquals(2, engine.sections().size(), "nothing that could change the answer happened");

    var stopped =
        "The engine stopped, so blocks are drawn as last connected, and newly painted ones as"
            + " written.";
    onEdt(() -> {
      engine.state(LanguageServer.State.STOPPED);
      return null;
    });
    flush();
    assertEquals(stopped, unconnected(editor));
    assertEquals(List.of(true, true, true), joined(editor));
    onEdt(() -> {
      editor.moveTo(1, 0);
      editor.chooseFill("stone");
      editor.paintCell();
      return null;
    });
    flush();
    assertEquals(List.of(true, true, true), joined(editor), "no painting without an engine");
    assertEquals(2, engine.sections().size());

    // A restarted engine has not checked the design again yet.
    onEdt(() -> {
      engine.checking();
      engine.state(LanguageServer.State.READY);
      return null;
    });
    flush();
    assertEquals(3, engine.sections().size());
    assertEquals(checking, unconnected(editor));
    assertEquals(List.of(false, false, false), joined(editor));
    onEdt(() -> {
      engine.compiled("compile-2");
      return null;
    });
    flush();
    assertEquals(4, engine.sections().size(), "the same compile as before the restart");
    assertEquals(List.of(true, true, true), joined(editor));
    assertNull(unconnected(editor));
  }

  @Test
  void aKitsFindingIsNotSaidToBeTheDesigns() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.compiled(null);
    var list = new AtomicReference<Path>(temporary.resolve("blocks.json"));
    engine.chooses("1".repeat(64));
    engine.diagnostics(
        List.of(
            new LanguageServer.Diagnostic(
                "data/kits/other.aekit", 0, 0, 1, 1, "AE0001", "", "", "A finding.")));

    var editor = opened(engine, list);

    assertEquals(
        "The engine has no checked design to connect with, so blocks are drawn as written.",
        unconnected(editor));
  }

  @Test
  void theNoteAndTheBlockListFollowWhatTheEngineHas() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.compiled(null);
    var list = new AtomicReference<Path>();
    var editor = opened(engine, list);
    var asWritten = ", so blocks are drawn as written.";
    assertEquals("No world snapshot and block list are chosen" + asWritten, unconnected(editor));
    assertNull(bay(editor).blockList());

    list.set(temporary.resolve("blocks.json"));
    onEdt(() -> {
      engine.chooses("1".repeat(64));
      return null;
    });
    flush();
    assertEquals(
        "The engine has no checked design to connect with" + asWritten, unconnected(editor));
    assertEquals(list.get(), bay(editor).blockList());

    engine.diagnostics(
        List.of(
            new LanguageServer.Diagnostic("site.ae", 0, 0, 1, 1, "AE0001", "", "", "A finding.")));
    onEdt(() -> {
      engine.compiled(null);
      return null;
    });
    flush();
    assertEquals("The design has findings" + asWritten, unconnected(editor));
    assertEquals(1, engine.sections().size());

    onEdt(() -> {
      engine.compiled("compile-3");
      return null;
    });
    flush();
    assertNull(unconnected(editor));
    assertEquals(List.of(true, true, true), joined(editor));
  }

  @Test
  void theNoteSaysStudioRanOutOfMemoryOverTheSectionsReply() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.unreadable("ae/workspace/section", new OutOfMemoryError("Java heap space"));
    var states = states(engine, new AtomicInteger());

    follow(states, question(grids(engine), 0));

    assertEquals(
        "Studio ran out of memory reading the engine’s reply, so blocks are drawn as written.",
        note(states));
  }

  @Test
  void theNoteSaysStudioCouldNotReadTheReplyAboutThePaintedKit() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var grids = grids(engine);
    var states = states(engine, new AtomicInteger());
    follow(states, question(grids, 0));
    engine.unreadable("ae/workspace/section", new AssertionError());

    var painted = paint(grids, 0, 1, "wood");
    follow(states, new KitStates.Question(KIT.replace("|s.|", "|sw|"), false, painted, 0));

    assertEquals(
        "Studio couldn’t read the engine’s reply, so blocks are drawn as last connected, and"
            + " newly painted ones as written.",
        note(states));
  }

  /// A stroke reaches the text through a paint request, whose reply is read as any other.
  @Test
  void aStrokeWhosePaintReplyCannotBeReadSaysItWasStudio() throws Exception {
    var engine = new FakeKitEngine();
    var editor = editor(engine);
    engine.unreadable("ae/workspace/paint", new AssertionError());

    onEdt(() -> {
      editor.moveTo(1, 0);
      editor.chooseFill("wood");
      editor.paintCell();
      return null;
    });
    flush();

    assertEquals(
        "Studio couldn’t read the engine’s reply. Nothing was painted.",
        onEdt(() -> grid.kit.refusal()));
    assertEquals(KIT, onEdt(grid::text));
  }

  /// A section request that throws at once leaves no reply to end the question.
  @Test
  void aQuestionThatCannotBePutIsNotWaitedFor() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var grids = grids(engine);
    var states = states(engine, new AtomicInteger());
    engine.cannotAsk("ae/workspace/section", new OutOfMemoryError("Java heap space"));
    var painted =
        new KitStates.Question(KIT.replace("|s.|", "|sw|"), false, paint(grids, 0, 1, "wood"), 0);

    // Caught here, since JUnit gives up the whole run for an OutOfMemoryError that reaches it.
    Callable<String> ask =
        () -> {
          try {
            states.follow(painted);
            return states.note();
          } catch (Error thrown) {
            return "the question threw it";
          }
        };

    assertEquals(
        "Studio ran out of memory asking the engine how these blocks connect, so they’re drawn as"
            + " written.",
        onEdt(ask));
    engine.canAsk("ae/workspace/section");
    follow(states, question(grids, 0));
    assertEquals(1, engine.couldNotAsk("ae/workspace/section"));
    assertNull(note(states));
    assertNotNull(block(states, "wall", 0, "stone"));
  }

  @Test
  void aKitStudioRunsOutOfMemoryReadingSaysSo() throws Exception {
    var engine = new FakeKitEngine();
    engine.unreadable("ae/workspace/kit", new OutOfMemoryError("Java heap space"));
    var file = temporary.resolve("kit.aekit");
    Files.writeString(file, KIT);
    var document = TextGrid.document(engine.server(), file, KIT).kit;
    var view =
        onEdt(() -> {
          var opened =
              new KitView(document, file, "kit.aekit", null, engine.server(), host(grid -> {}));
          opened.start();
          return opened;
        });
    flush();

    var said = onEdt(() -> texts(named(view, "kitState")));
    assertTrue(said.contains("Studio couldn’t read this kit"), said.toString());
    assertTrue(
        said.contains("Studio ran out of memory reading the engine’s reply."), said.toString());
  }

  /// The paint request is encoded on the event thread, where a large kit can run out of memory.
  @Test
  void aStrokeWhosePaintRequestCannotBeMadeSaysWhyAndCanBeTriedAgain() throws Exception {
    var engine = new FakeKitEngine();
    var editor = editor(engine);
    engine.cannotAsk("ae/workspace/paint", new OutOfMemoryError("Java heap space"));
    var sentence = "Studio ran out of memory asking the engine to paint. Nothing was painted.";

    // Caught here, since JUnit gives up the whole run for an OutOfMemoryError that reaches it.
    Callable<String> stroke =
        () -> {
          try {
            editor.moveTo(1, 0);
            editor.chooseFill("wood");
            editor.paintCell();
            return grid.kit.refusal();
          } catch (Error thrown) {
            return "the stroke threw it";
          }
        };

    assertEquals(sentence, onEdt(stroke));
    assertEquals(sentence, onEdt(stroke));
    assertEquals(2, engine.couldNotAsk("ae/workspace/paint"));
    assertFalse(onEdt(grid.kit::pending));
    assertEquals(KIT, onEdt(grid::text));
    engine.canAsk("ae/workspace/paint");
    onEdt(stroke);
    flush();
    assertEquals(KIT.replace("|s.|", "|sw|"), onEdt(grid::text));
  }

  @Test
  void theNoteNamesTheBlocksTheBlockListDoesNotHave() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    // As the engine answers when the list it compiled with lacks them too.
    engine.doesNotKnow("fake:tie", "fake:wood");
    var list = new AtomicReference<>(blockList("stone", "wood", "tie"));
    var editor = opened(engine, list);
    assertNull(unconnected(editor));

    // An older list, without two of the blocks the section sets.
    list.set(blockList("stone"));
    chooseAgain(engine, "1");
    // No block here has a model, so one line says both of each block the list lacks.
    assertEquals(
        "Studio has no model for fake:stone, so it shows its paint color.\n"
            + "The block list doesn’t have fake:tie and fake:wood, so they show their paint colors.",
        note(editor));
    onEdt(() -> {
      var note = (Prose) named(editor, "kitPreviewNote");
      assertTrue(note.isVisible());
      assertEquals(note.getText(), note.getAccessibleContext().getAccessibleName());
      return null;
    });

    list.set(blockList("stone", "tie"));
    chooseAgain(engine, "2");
    assertEquals(
        "The block list doesn’t have fake:wood, so it shows its paint color.", unconnected(editor));

    list.set(blockList("stone", "wood", "tie"));
    chooseAgain(engine, "3");
    assertNull(unconnected(editor));

    // With no list, nothing says which blocks one would have.
    list.set(null);
    chooseAgain(engine, "4");
    assertNull(unconnected(editor));
  }

  @Test
  void theNoteNamesThreeBlocksOrTwoAndHowManyMore() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.doesNotKnow("fake:one", "fake:two", "fake:three", "fake:four", "fake:five");
    var kit = "one=a two=b three=c four=d five=e\n[wall]\nleft |abcdeab| right\n";
    var list = new AtomicReference<>(blockList("four", "five"));
    var editor = opened(engine, kit, list);
    assertEquals(
        "The block list doesn’t have fake:one, fake:two and fake:three, so they show their paint"
            + " colors.",
        unconnected(editor));

    list.set(blockList());
    chooseAgain(engine, "1");
    assertEquals(
        "The block list doesn’t have fake:one, fake:two and 3 more blocks, so they show their paint"
            + " colors.",
        unconnected(editor));
  }

  @Test
  void aBlockWithAModelThatTheBlockListLacksIsDrawnAsWritten() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.doesNotKnow("fake:stone", "fake:wood");
    var archive = KitPreviewFixtures.archive(temporary);
    try (var zip = FileSystems.newFileSystem(archive)) {
      var states = Files.createDirectories(zip.getPath("assets", "fake", "blockstates"));
      Files.writeString(
          states.resolve("stone.json"),
          "{\"variants\":{\"\":{\"model\":\"minecraft:block/smooth_stone\"}}}");
    }
    var list = new AtomicReference<>(blockList("wood", "tie"));
    var editor = opened(engine, SHAPE, list, archive);
    var bare = "Studio has no model for fake:tie and fake:wood, so they show their paint colors.\n";
    assertEquals(
        bare + "The block list doesn’t have fake:stone, so it’s drawn as written.", note(editor));

    // One of the two has no model, so the line about models still names it.
    list.set(blockList("tie"));
    chooseAgain(engine, "1");
    assertEquals(
        bare + "The block list doesn’t have fake:stone and fake:wood, so they’re drawn as written.",
        note(editor));
  }

  /// A finding keeps the engine on the compile it had, with that compile's block list, so a list
  /// chosen since can have a block the engine connected without knowing.
  @Test
  void aBlockTheAnswerCameWithoutIsSaidToBeFromAnotherList() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.doesNotKnow("fake:wood");
    var list = new AtomicReference<>(listWhereWoodStands());
    var editor = opened(engine, list);

    assertEquals(
        "The site was last checked with another block list, so fake:wood is drawn as written.",
        unconnected(editor));
  }

  /// The other way round: the engine knew the block, so the list chosen now says nothing of it.
  @Test
  void aBlockTheEngineKnewIsNotSaidToBeMissingFromTheList() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var list = new AtomicReference<>(blockList("stone", "tie"));
    var editor = opened(engine, list);

    assertNull(unconnected(editor));
  }

  @Test
  void aPropertyTheKitWritesIsNotTakenForOneTheEngineKnew() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.writes("wood", Map.of("axis", "x"));
    engine.doesNotKnow("fake:wood");
    var list = new AtomicReference<>(blockList("stone", "tie"));
    var editor = opened(engine, list);

    assertEquals(
        "The block list doesn’t have fake:wood, so it shows its paint color.", unconnected(editor));
  }

  /// With no checked compile the engine gives the kit's own blocks, which say nothing of any list.
  @Test
  void withoutACheckedCompileNoBlockIsSaidToBeFromAnotherList() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    engine.compiled(null);
    var list = new AtomicReference<>(listWhereWoodStands());
    var editor = opened(engine, list);

    var note = note(editor);

    assertFalse(note.contains("last checked with another block list"), note);
  }

  // With no textures every cell is its paint color, so how a block is written can't be seen.
  @Test
  void theNoteSaysNothingOfTheBlockListWithoutTextures() throws Exception {
    var engine = new FakeKitEngine();
    var editor = editor(engine);
    var list = blockList();
    onEdt(() -> {
      editor.previewWith(
          new KitPreviewFixtures.Scene(null), () -> list, engine.server(), Runnable::run);
      return null;
    });
    flush();
    assertEquals("Paint colors: no block textures yet.", note(editor));
  }

  @Test
  void aSaveAsksAboutTheSavedKit() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var editor = editor(engine);
    // Over textures, so that the note says how the blocks connect.
    var scene = new KitPreviewFixtures.Scene(KitPreviewFixtures.archive(temporary));
    onEdt(() -> {
      editor.previewWith(scene, () -> null, engine.server(), Runnable::run);
      return null;
    });
    flush();
    engine.refuseSections(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
    onEdt(() -> {
      editor.moveTo(1, 0);
      editor.chooseFill("wood");
      editor.paintCell();
      return null;
    });
    flush();
    assertEquals(
        "The engine couldn’t work out how these blocks connect, so they’re drawn as last connected,"
            + " and newly painted ones as written.",
        unconnected(editor));
    engine.connects();
    onEdt(() -> {
      editor.moveTo(0, 0);
      editor.chooseFill("wood");
      editor.paintCell();
      return null;
    });
    flush();
    assertNull(unconnected(editor));
    assertEquals(grid.text(), engine.sections().getLast().get("text"));
  }

  @Test
  void anotherSectionIsAskedAboutWhenItIsShown() throws Exception {
    var engine = new FakeKitEngine();
    engine.connects();
    var editor = editor(engine);
    onEdt(() -> {
      editor.previewWith(
          new KitPreviewFixtures.Scene(null), () -> null, engine.server(), Runnable::run);
      return null;
    });
    flush();
    onEdt(() -> {
      editor.sections().setSelectedIndex(1);
      return null;
    });
    flush();
    assertEquals("post", engine.sections().getLast().get("section"));
    assertEquals(1, bay(editor).width());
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

  /// About what the kit pane gives the preview in a small window, where long block names make a
  /// long note.
  @Test
  void aLongNoteTakesAtMostHalfOfASmallPreview() throws Exception {
    var kit =
        "polished_blackstone_brick_wall=a waxed_weathered_cut_copper_stairs=b"
            + " light_weighted_pressure_plate=c chiseled_quartz_block=d\n"
            + "[wall]\nleft |abcd| right\n";
    var editor = opened(new FakeKitEngine(), kit, new AtomicReference<>(blockList()));

    onEdt(() -> {
      var canvas = named(editor, "kitPreviewCanvas");
      var pane = canvas.getParent();
      pane.setSize(330, 105);
      pane.doLayout();
      var note = (Prose) named(editor, "kitPreviewNote");
      var whole = note.getAccessibleContext().getAccessibleName();
      int line = note.getFontMetrics(note.getFont()).getHeight();

      assertTrue(canvas.getHeight() >= 53, "preview " + canvas.getHeight());
      assertTrue(note.getHeight() > 0 && note.getHeight() % line == 0, "note " + note.getHeight());
      assertTrue(canvas.getHeight() < note.getY() + 1, "the note lies under the preview");
      assertEquals(105, note.getY() + note.getHeight());
      // What is in view fits, and its last line says that more follows.
      var shown = note.getText();
      assertEquals(note.getPreferredSize().height, note.getHeight());
      assertTrue(shown.endsWith("…"), shown);
      assertTrue(whole.startsWith(shown.substring(0, shown.length() - 1)), shown);
      // All of it is still there to read.
      assertTrue(whole.contains("chiseled_quartz_block") || whole.contains("2 more"), whole);
      assertEquals(unspaced(whole), unspaced(note.getToolTipText()));
      assertEquals("", note.getAccessibleContext().getAccessibleDescription());

      // Cut where a sentence ends, the line still shows that more follows.
      var first = whole.substring(0, whole.indexOf('\n'));
      pane.setSize(2000, 2 * (line + StudioTheme.px("space-4")) + line);
      pane.doLayout();
      assertEquals(first.substring(0, first.length() - 1) + "…", note.getText());

      // With room again the whole note is back.
      pane.setSize(330, 400);
      pane.doLayout();
      assertEquals(whole, note.getText());
      assertEquals(note.getPreferredSize().height, note.getHeight());
      return null;
    });
  }

  private static String unspaced(String text) {
    return text.replaceAll("</?html>|<br>|\\s", "");
  }

  private static KitPreviewCanvas.Bay bay(KitEditor editor) throws Exception {
    return onEdt(() -> KitPreviewFixtures.bay(named(editor, "kitPreviewCanvas")));
  }

  /// Which of the cells drawn are the engine's blocks.
  private static List<Boolean> joined(KitEditor editor) throws Exception {
    return bay(editor).cells().stream()
        .map(cell -> "true".equals(cell.properties().get("joined")))
        .toList();
  }

  /// What the note says of how the blocks connect, under whatever it says of their models.
  private static String unconnected(KitEditor editor) throws Exception {
    return note(editor)
        .lines()
        .filter(line -> !line.startsWith("Studio has no model"))
        .findFirst()
        .orElse(null);
  }

  private static KitPreviewCanvas.Cell cell(
      EngineKits.Grids grids,
      int column,
      int row,
      String fill,
      String block,
      Map<String, String> properties)
      throws Exception {
    var token =
        grids.kit().fills().stream()
            .filter(each -> each.id().equals(fill))
            .findFirst()
            .orElseThrow()
            .colorToken();
    var color = onEdt(() -> StudioTheme.color(token));
    return new KitPreviewCanvas.Cell(column, row, block, properties, color.getRGB() & 0xffffff);
  }

  /// A block list with these blocks of the fake engine's and no others.
  private Path blockList(String... names) throws IOException {
    var blocks =
        Arrays.stream(names)
            .map(name -> "\"fake:" + name + "\":{\"states\":{\"default\":{}}}")
            .collect(Collectors.joining(",", "{\"blocks\":{", "}}"));
    // A stored list is named by its contents, so each has a file of its own.
    return Files.writeString(
        temporary.resolve("list-" + String.join("-", names) + ".json"), blocks);
  }

  /// A list with every block of [#SHAPE], where wood takes a property nothing writes.
  private Path listWhereWoodStands() throws IOException {
    return Files.writeString(
        temporary.resolve("list-standing.json"),
        """
        {"blocks":{"fake:stone":{"states":{"default":{}}},\
        "fake:wood":{"states":{"default":{"up":"true"}}},\
        "fake:tie":{"states":{"default":{}}}}}
        """);
  }

  private static void chooseAgain(FakeKitEngine engine, String digit) throws Exception {
    onEdt(() -> {
      engine.chooses(digit.repeat(64));
      return null;
    });
    flush();
  }

  /// The grid of [#SHAPE] in a pane as the workspace opens one, over textures, so that the note
  /// says more than that there are none.
  private KitEditor opened(FakeKitEngine engine, AtomicReference<Path> blockList) throws Exception {
    return opened(engine, SHAPE, blockList);
  }

  private KitEditor opened(FakeKitEngine engine, String text, AtomicReference<Path> blockList)
      throws Exception {
    return opened(engine, text, blockList, KitPreviewFixtures.archive(temporary));
  }

  private KitEditor opened(
      FakeKitEngine engine, String text, AtomicReference<Path> blockList, Path archive)
      throws Exception {
    var file = temporary.resolve("kit.aekit");
    Files.writeString(file, text);
    var document = TextGrid.document(engine.server(), file, text).kit;
    var scene = new KitPreviewFixtures.Scene(archive);
    var editor = new AtomicReference<KitEditor>();
    var host =
        host(grid -> {
          grid.previewWith(scene, blockList::get, engine.server(), Runnable::run);
          editor.set(grid);
        });
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      new KitView(document, file, "kit.aekit", null, engine.server(), host).start();
      return null;
    });
    flush();
    return editor.get();
  }

  /// A workspace with every action available, which is told of each grid that opens.
  private static KitView.Host host(Consumer<KitEditor> opened) {
    return new KitView.Host() {
      @Override
      public String unavailableReason(String actionId) {
        return null;
      }

      @Override
      public void run(String actionId) {}

      @Override
      public void openAsText(int line, int column) {}

      @Override
      public void openAsText(KitDocument.InText painted, EngineKits.Cell cell) {}

      @Override
      public void opened(KitEditor grid) {
        opened.accept(grid);
      }

      @Override
      public void save() {}
    };
  }

  /// Every text a component and its parts show.
  private static List<String> texts(Component component) {
    var texts = new ArrayList<String>();
    if (component instanceof JLabel label) texts.add(label.getText());
    if (component instanceof JTextComponent area) texts.add(area.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) texts.addAll(texts(child));
    return texts;
  }

  private StudioDocument document() throws IOException {
    return document(KIT);
  }

  private StudioDocument document(String text) throws IOException {
    Files.writeString(temporary.resolve("kit.aekit"), text);
    return StudioDocument.openInSite(temporary, Path.of("kit.aekit"));
  }

  private EngineKits.Grids grids(FakeKitEngine engine) throws Exception {
    return grids(engine, KIT);
  }

  private EngineKits.Grids grids(FakeKitEngine engine, String text) throws Exception {
    var kits = new EngineKits(engine.server());
    return (EngineKits.Grids) onEdt(() -> kits.read(text)).get(10, TimeUnit.SECONDS);
  }

  private KitEditor editor(FakeKitEngine engine) throws Exception {
    return editor(engine, KIT);
  }

  private KitEditor editor(FakeKitEngine engine, String text) throws Exception {
    var file = temporary.resolve("kit.aekit");
    Files.writeString(file, text);
    grid = TextGrid.open(engine.server(), file, text, null);
    return grid.editor;
  }

  private static KitStates states(FakeKitEngine engine, AtomicInteger told) {
    return new KitStates(engine.server(), told::incrementAndGet);
  }

  private static KitStates.Question question(EngineKits.Grids grids, int section) {
    return new KitStates.Question(KIT, false, grids, section);
  }

  private static EngineKits.Grids paint(
      EngineKits.Grids grids, int section, int cell, String paint) {
    var sections = new ArrayList<>(grids.kit().sections());
    var shown = sections.get(section);
    var cells = new ArrayList<>(shown.cells());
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
