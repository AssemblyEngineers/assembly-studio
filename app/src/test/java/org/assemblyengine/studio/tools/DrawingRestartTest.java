package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// A worker restart ends the connection's ids, never the drawing. The person's points, chosen
/// height and redraw offer stay, and the next action opens a fresh session on the replacement.
class DrawingRestartTest {
  private static final Target TARGET = Target.of("ends.ae", new WorkspaceEdit.Position(0, 0));
  private static final ToolClient.ToolInfo BOX =
      new ToolClient.ToolInfo(
          "fixture.gate",
          "box",
          List.of("abutment"),
          List.of(),
          List.of(),
          List.of(),
          Optional.of(new ToolClient.Box()));
  private static final Point CORNER = new Point(1, 2, 3);
  private static final Point OPPOSITE = new Point(5, 12, 9);

  private Channel channel;
  private ToolSession session;

  @BeforeEach
  void create() throws Exception {
    edt(() -> {
      channel = new Channel();
      session =
          new ToolSession(
              channel,
              new ToolSession.Host() {
                @Override
                public String text(String path) {
                  return "original";
                }

                @Override
                public void apply(WorkspaceEdit edit, Consumer<String> done) {
                  done.accept(null);
                }
              });
    });
  }

  @AfterEach
  void close() throws Exception {
    edt(() -> session.close());
  }

  @Test
  void aRestartWithPointsPlacedKeepsThemAndTheNextActionUsesAFreshSession() throws Exception {
    edt(() -> {
      begin("1");
      session.addCell(CORNER);

      restart();

      assertNull(session.session(), "the old id is gone");
      assertEquals(List.of(CORNER), session.drawing());
      assertTrue(session.canRetry());
      session.retry();
      channel.reply("ae/tool/begin", begun("9"));
      assertEquals("9", session.session());
      assertEquals(List.of(CORNER), session.drawing());
      assertEquals(0, channel.count("ae/tool/cancel"), "the old id is never cancelled afresh");
    });
  }

  @Test
  void aRestartDuringHeightSelectionKeepsTheChosenHeight() throws Exception {
    edt(() -> {
      begin("1");
      session.addCell(CORNER);
      session.oppositeCorner(OPPOSITE);
      session.setHeight(20, true);
      var chosen = List.copyOf(session.drawing());
      assertTrue(session.heightFixed());

      restart();

      assertEquals(chosen, session.drawing());
      assertTrue(session.heightFixed());
      session.retry();
      channel.reply("ae/tool/begin", begun("9"));
      assertEquals(chosen, session.drawing());
      assertTrue(session.heightFixed());
      assertEquals("9", session.session());
    });
  }

  @Test
  void aRestartKeepsAHostDraftAndItsPoints() throws Exception {
    edt(() -> {
      session.beginDrawing(hostDraft(List.of()));
      session.addCell(CORNER);

      restart();

      assertNotNull(session.hostDraft());
      assertEquals(List.of(CORNER), session.drawing());
      assertEquals("The engine connection changed. Your drawing is kept.", session.message());
      session.addCell(OPPOSITE);
      assertEquals(2, session.drawing().size(), "the draft still takes points");
    });
  }

  @Test
  void aRestartKeepsTheRedrawHeightOffer() throws Exception {
    edt(() -> {
      var written = new ArrayList<List<Point>>();
      session.beginDrawing(hostDraft(written));
      session.addCell(CORNER);
      session.oppositeCorner(OPPOSITE);
      session.setHeight(20, true);
      session.commit();
      assertEquals(1, written.size());
      assertTrue(session.hasRedrawHeightOffer());

      restart();

      assertTrue(
          session.hasRedrawHeightOffer(), "the offer is part of the drawing, not the worker");
    });
  }

  @Test
  void backDuringAHeightChangeReturnsToTheRedrawnFootprintsOffer() throws Exception {
    edt(() -> {
      var written = new ArrayList<List<Point>>();
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Update pad",
              "",
              false,
              new ToolClient.Box(),
              List.of(),
              (points, done) -> {
                written.add(points);
                done.accept(null);
              },
              (footprint, points, done) -> done.accept(null)));
      session.addCell(CORNER);
      session.oppositeCorner(OPPOSITE);
      session.setHeight(20, true);
      session.commit();
      assertTrue(session.hasRedrawHeightOffer());
      assertEquals("Box bottom Y -2 · Box top Y 20", session.redrawHeightFacts());

      session.changeHeight();
      assertEquals("Change height (pad)", session.hostDraft().title());
      assertEquals("Update pad", session.hostDraft().finishLabel());
      assertTrue(session.heightOnly());
      session.removeCell();

      assertNull(session.hostDraft());
      assertTrue(session.hasRedrawHeightOffer());
      assertEquals("Height change cancelled. The redrawn footprint is kept.", session.message());
      assertEquals(1, written.size(), "going back writes nothing");
    });
  }

  @Test
  void aRestartAfterAFinishedDrawingClaimsNothingAboutIt() throws Exception {
    edt(() -> {
      session.beginDrawing(hostDraft(new ArrayList<>()));
      session.addCell(CORNER);
      session.oppositeCorner(OPPOSITE);
      session.commit();
      assertTrue(session.hasRedrawHeightOffer());
      String before = session.message();

      restart();

      assertTrue(session.hasRedrawHeightOffer());
      assertEquals(before, session.message(), "the drawing was already saved");
    });
  }

  @Test
  void aHostSaveThatSucceedsAfterARestartFinishesTheDrawing() throws Exception {
    edt(() -> {
      var save = savingHostDraft();
      assertNotNull(session.unavailableReason("cancel"), "a save in progress can’t be cancelled");

      restart();

      assertTrue(session.busy(), "the save is still waiting for its answer");
      assertSaysNothingAboutTheOutcome(session.message());
      assertEquals(
          "The engine connection changed while saving. Wait for the result, or cancel to stop"
              + " waiting.",
          session.message());
      save.getFirst().accept(null);

      assertFalse(session.busy());
      assertNull(session.hostDraft());
      assertTrue(session.drawing().isEmpty());
      assertTrue(session.hasRedrawHeightOffer());
      assertEquals("", session.message());
    });
  }

  @Test
  void aHostSaveThatFailsAfterARestartKeepsTheDrawingToFinishAgain() throws Exception {
    edt(() -> {
      var save = savingHostDraft();
      var drawn = List.copyOf(session.drawing());

      restart();
      save.getFirst().accept("Pad wasn’t saved. The engine stopped while Studio was waiting.");

      assertFalse(session.busy());
      assertEquals(drawn, session.drawing());
      assertEquals(
          "Pad wasn’t saved. The engine stopped while Studio was waiting.", session.message());
      assertNull(session.finishRefusal(), "the drawing can be finished again");
      session.commit();
      assertEquals(2, save.size(), "finishing again saves on the replacement connection");
    });
  }

  @Test
  void aHostSaveThatNeverAnswersAfterARestartCanBeLeft() throws Exception {
    edt(() -> {
      var save = savingHostDraft();

      restart();
      assertNull(session.unavailableReason("cancel"), "the person can stop waiting");
      session.cancel();

      assertFalse(session.busy());
      assertNull(session.hostDraft());
      assertSaysNothingAboutTheOutcome(session.message());
      assertNull(session.unavailableReason("begin"), "another drawing can start");

      String stopped = session.message();
      save.getFirst().accept(null);
      assertFalse(session.hasRedrawHeightOffer(), "a late answer belongs to the abandoned save");
      assertEquals(stopped, session.message());
    });
  }

  /// A host draft whose print waits for the test to answer, finished and saving.
  private List<Consumer<String>> savingHostDraft() {
    var saves = new ArrayList<Consumer<String>>();
    session.beginDrawing(
        new ToolSession.HostDraft(
            "Pad",
            "",
            false,
            new ToolClient.Box(),
            List.of(),
            (points, done) -> saves.add(done),
            (footprint, points, done) -> done.accept(null)));
    session.addCell(CORNER);
    session.oppositeCorner(OPPOSITE);
    session.commit();
    assertEquals(1, saves.size());
    assertTrue(session.busy());
    return saves;
  }

  private static void assertSaysNothingAboutTheOutcome(String message) {
    for (var claim : List.of("kept", "wasn’t saved", "not saved", "changed.", "finished"))
      assertFalse(message.contains(claim), message);
  }

  @Test
  void aLateReplyFromTheOldWorkerNeverReachesTheRestoredDraft() throws Exception {
    edt(() -> {
      begin("1");
      session.addCell(CORNER);
      session.oppositeCorner(OPPOSITE);
      session.commit();
      var late = channel.pending("ae/tool/gesture");

      restart();
      session.retry();
      channel.reply("ae/tool/begin", begun("9"));
      late.reply().complete(Map.of());

      assertEquals("9", session.session());
      assertEquals(0, channel.count("ae/tool/commit"));
      assertEquals(2, session.drawing().size());
    });
  }

  private ToolSession.HostDraft hostDraft(List<List<Point>> written) {
    return new ToolSession.HostDraft(
        "Pad",
        "",
        false,
        new ToolClient.Box(),
        List.of(),
        (points, done) -> {
          written.add(points);
          done.accept(null);
        },
        (footprint, points, done) -> done.accept(null));
  }

  private void begin(String id) {
    session.begin(BOX, TARGET);
    channel.reply("ae/tool/begin", begun(id));
  }

  private void restart() {
    channel.generation++;
    session.connectionChanged("The engine connection changed.");
  }

  private static Object begun(String id) {
    var state = new LinkedHashMap<>(Json.object(recordedBegun()));
    state.put("session", id);
    return state;
  }

  private static Object recordedBegun() {
    var root = Path.of(System.getProperty("studio.root", "."));
    try (var lines = Files.lines(root.resolve("demo/serve/tool.jsonl"))) {
      return lines
          .map(line -> Json.object(Json.parse(line)))
          .filter(recording -> "ae/tool/begin".equals(recording.get("method")))
          .findFirst()
          .orElseThrow()
          .get("result");
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static void edt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private static final class Channel implements ServeChannel {
    record Request(String method, CompletableFuture<Object> reply) {}

    final List<Request> requests = new ArrayList<>();
    volatile long generation;

    @Override
    public long generation() {
      return generation;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      var reply = new CompletableFuture<Object>();
      requests.add(new Request(method, reply));
      return reply;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return true;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }

    Request pending(String method) {
      return requests.stream()
          .filter(request -> request.method().equals(method) && !request.reply().isDone())
          .findFirst()
          .orElseThrow(() -> new AssertionError("No pending " + method));
    }

    void reply(String method, Object result) {
      pending(method).reply().complete(result);
    }

    long count(String method) {
      return requests.stream().filter(request -> request.method().equals(method)).count();
    }
  }
}
