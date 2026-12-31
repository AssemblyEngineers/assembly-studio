package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicHTML;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.ToolClient.Axis;
import org.assemblyengine.studio.serve.ToolClient.HandleSpec;
import org.assemblyengine.studio.serve.ToolGestureFixtures;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ToolSessionTest {
  private static final String PREVIEW_SEQUENCE = "ae/tool/preview-sequence";
  private static final Point POINT = new Point(4, 7, 0);
  private static final ToolClient.ToolInfo TOOL =
      new ToolClient.ToolInfo(
          "fixture.gate",
          "drag",
          List.of("abutment"),
          List.of(new HandleSpec("corner", List.of(Axis.X, Axis.Z), 500)),
          List.of(),
          List.of());
  private static final JobClient.Solver SOLVER =
      new JobClient.Solver("fixture.gate", "profile", List.of("deck"));
  private static final Target TARGET = Target.of("ends.ae", new WorkspaceEdit.Position(0, 0));
  private static final Target JOB_TARGET = Target.of("decks.ae", new WorkspaceEdit.Position(0, 0));
  private static final Object BEGUN =
      recorded("tool.jsonl", "method", "ae/tool/begin").get("result");
  private static final Object COMMITTED =
      recorded("tool.jsonl", "method", "ae/tool/commit").get("result");
  private static final Object STARTED =
      recorded("job.jsonl", "method", "ae/job/start").get("result");
  private static final Object RESULT =
      recorded("job.jsonl", "method", "ae/job/result").get("result");
  private static final String JOB = (String) Json.object(STARTED).get("job");
  private static final String PICK_NOT_TAKEN =
      "The selection didn’t change. Check the selected elements and preview again.";
  private static final String RANGE_NOT_TAKEN =
      "The range didn’t change. Check both endpoints and preview again.";
  private static final String DRAWING_NOT_SAVED =
      "The drawing wasn’t saved. Check the draft before finishing again.";
  private Channel channel;
  private Host host;
  private ToolSession session;
  private int changes;

  private void beginSequence() {
    session.begin(sequenceTool(), TARGET);
    channel.reply("ae/tool/begin", BEGUN);
  }

  private static ToolClient.ToolInfo sequenceTool() {
    return new ToolClient.ToolInfo(
        "fixture",
        "draw",
        List.of("piece"),
        List.of(),
        List.of(),
        List.of(),
        Optional.of(new ToolClient.Sequence(2, 4, false, true)));
  }

  private static Object sequenceDeclaration(boolean preview) {
    var gesture =
        new LinkedHashMap<String, Object>(
            Map.of("type", "sequence", "min", 2L, "max", 4L, "closed", false));
    if (preview) gesture.put("preview", true);
    return Map.of(
        "tools",
        List.of(
            Map.of(
                "component",
                "fixture",
                "name",
                "draw",
                "kinds",
                List.of("piece"),
                "handles",
                List.of(),
                "picks",
                List.of(),
                "ranges",
                List.of(),
                "gesture",
                gesture)));
  }

  private static Map<String, Object> preview(String text) {
    return Map.of(
        "session",
        "1",
        "overlay",
        List.of(
            Map.of("type", "column", "x", 4L, "z", 0L, "fromY", 7L, "toY", 10L, "style", "guide")),
        "text",
        text);
  }

  @Test
  void malformedSequencePreviewReportsAnUnreadableUpdateWithoutPublishingItsMarks()
      throws Exception {
    edt(() -> {
      beginSequence();
      session.addCell(POINT);
      channel.reply(PREVIEW_SEQUENCE, preview("First"));
    });
    edt(() -> {
      session.choosePointHeight(0, 7);
      channel.reply(PREVIEW_SEQUENCE, Map.of("session", "2", "overlay", List.of()));
    });
    edt(() -> {
      assertTrue(session.sequenceMarks().isEmpty());
      assertEquals("", session.sequenceExplanation());
      assertTrue(session.notice().details().contains(PREVIEW_SEQUENCE));
      assertEquals(List.of(POINT), session.drawing());
      assertTrue(host.applied.isEmpty());
      assertEquals(2, channel.count(PREVIEW_SEQUENCE));
    });
  }

  @Test
  void stoppedPreviewSessionRetainsTheDraftAndItsHeightOnRetry() throws Exception {
    edt(() -> {
      beginSequence();
      session.addCell(POINT);
      session.choosePointHeight(0, 7);
      channel.reply(PREVIEW_SEQUENCE, preview("Old"));
    });
    edt(() -> {
      channel
          .pending(PREVIEW_SEQUENCE)
          .reply()
          .completeExceptionally(
              ServeError.of(-32803, "Worker stopped", Map.of("reason", "tool_failure")));
    });
    edt(() -> {
      assertNull(session.session());
      assertTrue(session.canRetry());
      assertEquals(List.of(POINT), session.drawing());
      assertTrue(session.sequenceMarks().isEmpty());
      session.retry();
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(
          List.of(0L),
          Json.object(channel.pending(PREVIEW_SEQUENCE).params().get("gesture"))
              .get("explicitHeights"));
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void selectionChangesInvalidateBothMarksAndInFlightReplies() throws Exception {
    edt(() -> {
      var info =
          new ToolClient.ToolInfo(
              TOOL.component(),
              TOOL.name(),
              TOOL.kinds(),
              TOOL.handles(),
              List.of(new ToolClient.PickSpec("targets", List.of("route"), 1, 2)),
              List.of(new ToolClient.RangeSpec("station")),
              Optional.of(new ToolClient.Sequence(2, 4, false, true)));
      beginGestures(info, Map.of());
      session.addCell(POINT);
      channel.reply(PREVIEW_SEQUENCE, preview("First selection"));
    });
    edt(() -> {
      assertEquals(1, session.sequenceMarks().size());
      session.choosePointHeight(0, 7);
      session.pick("targets", List.of("a"));
      assertTrue(session.sequenceMarks().isEmpty());
      replyInputChanged("ae/tool/pick", Map.of());
      channel.reply(PREVIEW_SEQUENCE, preview("Old selection"));
    });
    edt(() -> {
      assertEquals("", session.sequenceExplanation());
      assertEquals(List.of("a"), session.picks().getFirst().elements());
      assertEquals(3, channel.count(PREVIEW_SEQUENCE));
      assertEquals(
          List.of(0L),
          Json.object(channel.pending(PREVIEW_SEQUENCE).params().get("gesture"))
              .get("explicitHeights"));
      channel.reply(PREVIEW_SEQUENCE, preview("New selection"));
    });
    edt(() -> {
      assertEquals("New selection", session.sequenceExplanation());
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void onlyTheLatestDraftCanShowAReplyEvenAfterReturningToTheSameCoordinates() throws Exception {
    edt(() -> {
      beginSequence();
      session.previewPoint(POINT);
      assertTrue(session.drawing().isEmpty());
      for (int i = 0; i < 300; i++) session.previewPoint(new Point(i, 3, 2));
      session.previewPoint(POINT);
      assertEquals(1, channel.count(PREVIEW_SEQUENCE));
      channel.reply(PREVIEW_SEQUENCE, preview("Stale answer"));
    });
    edt(() -> {
      assertEquals(2, channel.count(PREVIEW_SEQUENCE));
      assertEquals("", session.sequenceExplanation());
      assertTrue(session.sequenceMarks().isEmpty());
      session.previewPoint(null);
      channel.refuse(PREVIEW_SEQUENCE, Map.of("gesture", "sequence", "text", "Stale refusal"));
    });
    edt(() -> {
      assertEquals(2, channel.count(PREVIEW_SEQUENCE));
      assertEquals("", session.sequenceExplanation());
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void aRefusalKeepsTheEarlierPreviewAndFinishDoesNotWaitForTheHoveredPoint() throws Exception {
    edt(() -> {
      beginSequence();
      session.addCell(POINT);
      channel.reply(PREVIEW_SEQUENCE, preview("Clear above"));
    });
    edt(() -> {
      assertEquals("Clear above", session.sequenceExplanation());
      assertEquals(1, session.sequenceMarks().size());
      session.addCell(POINT);
      session.choosePointHeight(1, 7);
      channel.refuse(PREVIEW_SEQUENCE, Map.of("gesture", "sequence", "text", "Old refusal"));
    });
    edt(() -> {
      assertEquals("Previous preview · Clear above", session.sequenceExplanation());
      channel.refuse(PREVIEW_SEQUENCE, Map.of("gesture", "sequence", "text", "Too close"));
    });
    edt(() -> {
      assertEquals("Too close\nPrevious preview · Clear above", session.sequenceExplanation());
      assertEquals(1, session.sequenceMarks().size());
      assertNull(session.finishRefusal());
      session.previewPoint(new Point(6, 7, 0));
      var expected =
          Map.of(
              "type",
              "sequence",
              "points",
              List.of(POINT.toJson(), POINT.toJson()),
              "explicitHeights",
              List.of(1L));
      session.commit();
      assertEquals(expected, channel.pending("ae/tool/gesture").params().get("gesture"));
      assertTrue(session.sequenceMarks().isEmpty());
      channel.reply(PREVIEW_SEQUENCE, preview("After Finish"));
      channel.reply(
          "ae/tool/gesture",
          Map.of(
              "session",
              "1",
              "handles",
              List.of(),
              "overlay",
              List.of(),
              "edit",
              Json.object(COMMITTED).get("edit")));
      channel.reply("ae/tool/commit", COMMITTED);
    });
    edt(() -> {
      assertEquals("", session.sequenceExplanation());
      assertEquals(1, host.applied.size());
      assertEquals(1, channel.count("ae/tool/commit"));
    });
  }

  @Test
  void heightChoicesFollowTheirVerticesAcrossReindexingRefusalAndReopening() throws Exception {
    edt(() -> {
      beginSequence();
      session.addCell(POINT);
      session.addCell(POINT);
      session.choosePointHeight(0, 7);
      session.choosePointHeight(1, 9);
      session.insertDraftPoint(0, POINT);
      session.moveDraftPoint(1, POINT);
      session.removeDraftPoint(0);
      session.addCell(POINT);
      session.choosePointHeight(2, 7);
      session.removeCell();
      var expected =
          Map.of(
              "type",
              "sequence",
              "points",
              List.of(POINT.toJson(), new Point(4, 9, 0).toJson()),
              "explicitHeights",
              List.of(1L));
      session.commit();
      assertEquals(expected, channel.pending("ae/tool/gesture").params().get("gesture"));
      channel.refuse("ae/tool/gesture", Map.of("gesture", "sequence", "text", "Try again"));
      host.text += " edited";
      session.commit();
      channel.reply("ae/tool/cancel", null);
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(expected, channel.pending("ae/tool/gesture").params().get("gesture"));
      assertTrue(host.applied.isEmpty());
      channel.refuse(PREVIEW_SEQUENCE, Map.of("gesture", "sequence", "text", "Old refusal"));
    });
    edt(() -> assertEquals("", session.sequenceExplanation()));
  }

  @Test
  void cancellationAndConnectionReplacementDiscardLateRepliesEvenWithAReusedSessionId()
      throws Exception {
    edt(() -> {
      beginSequence();
      session.addCell(POINT);
      session.cancel();
      channel.reply("ae/tool/cancel", null);
      channel.reply(PREVIEW_SEQUENCE, preview("Cancelled"));
      beginSequence();
      session.addCell(POINT);
      session.choosePointHeight(0, 7);
      channel.reply(PREVIEW_SEQUENCE, preview("Disconnected"));
      channel.generation++;
      session.connectionChanged("Disconnected");
      session.retry();
      channel.reply("ae/tool/list", sequenceDeclaration(true));
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(List.of(POINT), session.drawing());
      assertEquals(
          List.of(0L),
          Json.object(channel.pending(PREVIEW_SEQUENCE).params().get("gesture"))
              .get("explicitHeights"));
    });
    edt(() -> {
      assertTrue(session.sequenceMarks().isEmpty());
      assertEquals("", session.sequenceExplanation());
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void aReplacementWithoutPreviewCannotReceiveAReplayedDraft() throws Exception {
    edt(() -> {
      beginSequence();
      session.addCell(POINT);
      session.addCell(POINT);
      session.choosePointHeight(1, 7);
      channel.generation++;
      session.connectionChanged("Disconnected");
      session.retry();
      channel.reply("ae/tool/list", sequenceDeclaration(false));
      assertTrue(session.drawingError().contains("explicit heights"));
      assertTrue(session.canRetry());
      assertNull(session.session());
      session.commit();
      channel.reply("ae/tool/list", sequenceDeclaration(false));
      assertEquals(1, channel.count("ae/tool/begin"));
      assertEquals(1, channel.count(PREVIEW_SEQUENCE));
      assertEquals(0, channel.count("ae/tool/gesture"));
      assertEquals(0, channel.count("ae/tool/commit"));
      assertEquals(List.of(POINT, POINT), session.drawing());
      channel.reply(PREVIEW_SEQUENCE, preview("Disconnected"));
      session.retry();
      channel.reply("ae/tool/list", sequenceDeclaration(true));
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(
          List.of(1L),
          Json.object(channel.pending(PREVIEW_SEQUENCE).params().get("gesture"))
              .get("explicitHeights"));
    });
  }

  @Test
  void aReplacedConnectionCannotOpenScratchAfterALateDeclaration() throws Exception {
    edt(() -> {
      session.scratch(sequenceTool(), "ends.ae", "piece", "new_piece", null);
      channel.reply("ae/tool/scratch", BEGUN);
      session.addCell(POINT);
      session.addCell(POINT);
      session.choosePointHeight(0, 7);
      session.connectionChanged("Disconnected");
      session.retry();
      var late = channel.pending("ae/tool/list");
      session.connectionChanged("Disconnected again");
      late.reply().complete(sequenceDeclaration(true));
      assertEquals(1, channel.count("ae/tool/scratch"));
      session.commit();
      channel.reply("ae/tool/list", sequenceDeclaration(false));
      assertEquals(1, channel.count("ae/tool/scratch"));
      assertEquals(0, channel.count("ae/tool/gesture"));
      assertEquals(List.of(POINT, POINT), session.drawing());
      assertTrue(session.canRetry());
    });
  }

  @Test
  void changedTextReopensTheWorkerAndReplaysTheDraftBeforeCommit() throws Exception {
    edt(() -> {
      var tool =
          new ToolClient.ToolInfo(
              "fixture.gate",
              "box",
              List.of("abutment"),
              List.of(),
              List.of(),
              List.of(),
              Optional.of(new ToolClient.Box()));
      session.begin(tool, TARGET);
      channel.reply("ae/tool/begin", BEGUN);
      var a = new Point(1, 2, 3);
      var b = new Point(4, 8, 6);
      session.addCell(a);
      session.addCell(b);
      host.text += " edited";
      session.commit();
      channel.reply("ae/tool/cancel", null);
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(2, channel.count("ae/tool/begin"));
      assertEquals(List.of(a, b), session.drawing());
      assertEquals(
          Map.of("type", "box", "first", a.toJson(), "second", b.toJson()),
          channel.pending("ae/tool/gesture").params().get("gesture"));
      channel.reply(
          "ae/tool/gesture",
          Map.of(
              "session",
              session.session(),
              "handles",
              List.of(),
              "overlay",
              List.of(),
              "edit",
              Json.object(COMMITTED).get("edit")));
      channel.reply("ae/tool/commit", COMMITTED);
      assertEquals(1, host.applied.size());
      assertNull(session.tool());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRebaseListenerCannotSendTheOldCancellationToTheReplacement(boolean reportsGeneration)
      throws Exception {
    edt(() -> {
      var tool =
          new ToolClient.ToolInfo(
              TOOL.component(),
              TOOL.name(),
              TOOL.kinds(),
              TOOL.handles(),
              List.of(),
              List.of(),
              Optional.of(new ToolClient.Sequence(1, 10, false)));
      session.begin(tool, TARGET);
      channel.reply("ae/tool/begin", BEGUN);
      var point = new Point(1000, 5000, 1000);
      session.addCell(point);
      session.onChange(() -> {
        if ("Updating drawing…".equals(session.message())) {
          if (reportsGeneration) channel.generation++;
          session.connectionChanged(ToolSession.CONNECTION_CHANGED);
        }
      });

      host.text += " edited";
      session.commit();

      assertEquals(0, channel.count("ae/tool/cancel"));
      assertNull(session.session());
      assertEquals(List.of(point), session.drawing());
      assertTrue(session.canRetry());
    });
  }

  @Test
  void invalidFootprintAndHeightStayOpenUntilCorrected() throws Exception {
    edt(() -> {
      var kept = new ArrayList<List<Point>>();
      var lo = new Point(0, -64, 0);
      var hi = new Point(10, 20, 10);
      session.siteBounds(new Span(lo, hi));
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Add pad",
              new ToolClient.Box(),
              List.of(),
              (points, done) -> {
                kept.add(points);
                done.accept(null);
              }));
      session.addCell(new Point(-5, 21, 2));
      assertTrue(session.drawing().isEmpty());
      assertTrue(session.drawingError().contains("Y -64 to 20"));
      var first = new Point(-5, 4, 2);
      session.addCell(first);
      session.oppositeCorner(new Point(-2, 8, 3));
      assertEquals(List.of(first), session.drawing());
      assertNotNull(session.drawingError());
      session.oppositeCorner(new Point(8, 8, 7));
      assertEquals(0, session.drawing().getFirst().y());
      for (long invalid : List.of(0L, 21L, Long.MIN_VALUE, Long.MAX_VALUE)) {
        session.setHeight(invalid, true);
        assertNotNull(session.drawingError());
        assertFalse(session.heightFixed());
        session.commit();
        assertTrue(kept.isEmpty());
        assertNotNull(session.hostDraft());
      }
      session.removeCell();
      assertEquals(List.of(first), session.drawing(), "Backspace restores the original picked Y");
      session.oppositeCorner(new Point(8, 8, 7));
      session.setHeight(12, true);
      session.commit();
      assertEquals(List.of(List.of(new Point(-5, 0, 2), new Point(8, 12, 7))), kept);
      assertNull(session.hostDraft());
      assertEquals(0, channel.count("ae/tool/begin"), "host drawing never opens a worker tool");
    });
  }

  @Test
  void aBoxEdgeStaysOnItsSideOfTheOtherAndInsideTheSite() throws Exception {
    edt(() -> {
      session.siteBounds(new Span(new Point(0, -64, 0), new Point(10, 20, 10)));
      session.beginDrawing(new ToolSession.HostDraft("Add pad", box(), List.of(), (p, d) -> {}));
      session.addCell(new Point(1, 4, 1));
      session.oppositeCorner(new Point(5, 6, 5));
      var drawn = List.of(new Point(1, 0, 1), new Point(5, 14, 5));
      assertEquals(drawn, session.drawing());

      session.adjustBoxEdge(true, 15);
      assertEquals("Choose a bottom below the top.", session.drawingError());
      session.adjustBoxEdge(true, 14);
      assertEquals("Choose a bottom below the top.", session.drawingError());
      session.adjustBoxEdge(false, 0);
      assertEquals("Choose a top above the bottom.", session.drawingError());
      session.adjustBoxEdge(false, 21);
      assertEquals("Choose a height from Y -64 to 20.", session.drawingError());
      assertEquals(drawn, session.drawing());

      session.adjustBoxEdge(true, -2);
      assertNull(session.drawingError());
      assertEquals(List.of(new Point(1, -2, 1), new Point(5, 14, 5)), session.drawing());
    });
  }

  @Test
  void aHeightOnlyDrawingMayGiveItsBoxEqualEdges() throws Exception {
    edt(() -> {
      var box = List.of(new Point(1, 0, 1), new Point(5, 14, 5));
      session.beginHeight(new ToolSession.HostDraft("Height", box(), List.of(), (p, d) -> {}), box);
      session.adjustBoxEdge(true, 14);
      assertNull(session.drawingError());
      assertEquals(List.of(new Point(1, 14, 1), new Point(5, 14, 5)), session.drawing());
    });
  }

  @Test
  void aRepeatedHeightRefusalIsReportedOnce() throws Exception {
    edt(() -> {
      session.siteBounds(new Span(new Point(0, -64, 0), new Point(10, 20, 10)));
      session.beginDrawing(new ToolSession.HostDraft("Add pad", box(), List.of(), (p, d) -> {}));
      session.addCell(new Point(1, 4, 1));
      session.oppositeCorner(new Point(5, 6, 5));
      int before = changes;
      session.setHeight(30, true);
      assertEquals(before + 1, changes);
      session.setHeight(30, true);
      session.adjustBoxEdge(false, 30);
      assertEquals(before + 1, changes, "the same refusal is not reported again");
      assertEquals("Choose a height from Y -64 to 20.", session.drawingError());
    });
  }

  @Test
  void nudgingABoxEdgeAtTheEndOfTheCoordinateRangeDoesNothing() throws Exception {
    edt(() -> {
      session.beginDrawing(new ToolSession.HostDraft("Add pad", box(), List.of(), (p, d) -> {}));
      session.addCell(new Point(1, Long.MIN_VALUE, 1));
      session.oppositeCorner(new Point(5, Long.MIN_VALUE, 5));
      session.setHeight(Long.MAX_VALUE, false);
      var drawn = List.of(new Point(1, Long.MIN_VALUE, 1), new Point(5, Long.MAX_VALUE, 5));
      assertEquals(drawn, session.drawing());
      int before = changes;
      session.nudgeBoxEdge(false, 1);
      session.nudgeBoxEdge(true, -1);
      assertEquals(drawn, session.drawing());
      assertEquals(before, changes);
      assertNull(session.drawingError());
    });
  }

  private static ToolClient.Box box() {
    return new ToolClient.Box();
  }

  @Test
  void pickingALevelOutsideTheReachableRangeIsRefusedAtTheClick() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var kept = new ArrayList<List<Point>>();
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Pick pad level",
              "Pad level",
              true,
              new ToolClient.Sequence(1, 1, false),
              List.of(),
              (points, level, done) -> {
                kept.add(points);
                done.accept(null);
              },
              null,
              "Pick pad level",
              null,
              footprint -> Optional.of(new Contributions.LevelRange(-61, -59))));
      var prompt = new DrawingPrompt();
      prompt.update(session, false, true);
      assertEquals("Reachable levels: -61 to -59", session.levelRangeText());
      assertTrue(
          prompt.getAccessibleContext().getAccessibleDescription().contains("Reachable levels"),
          prompt.getAccessibleContext().getAccessibleDescription());

      session.addCell(new Point(4, -58, 6));

      assertTrue(kept.isEmpty());
      assertNotNull(session.hostDraft(), "The pick stays open to try again");
      assertEquals(
          "Level -58 can’t be reached. Reachable levels: -61 to -59.", session.drawingError());
      assertEquals(
          session.drawingError(),
          session.typedHeightError(-58),
          "A typed level is judged the same way");
      assertNull(session.typedHeightError(-60));

      session.addCell(new Point(4, -60, 6));

      assertEquals(List.of(List.of(new Point(4, -60, 6))), kept);
      assertNull(session.hostDraft());
    });
  }

  @Test
  void aRangeThatNeverArrivesOnlyReleasesTheUncancelledPick() throws Exception {
    var written = new CompletableFuture<List<Point>>();
    var writes = new ArrayList<List<Point>>();
    var cancelled = new Point(4, -58, 6);
    var kept = new Point(4, -59, 6);
    edt(() -> {
      var draft =
          new ToolSession.HostDraft(
              "Pick pad level",
              "Pad level",
              true,
              new ToolClient.Sequence(1, 1, false),
              List.of(),
              (points, level, done) -> {
                writes.add(points);
                written.complete(points);
                done.accept(null);
              },
              null,
              "Pick pad level",
              null,
              footprint -> Optional.empty());
      session.beginDrawing(draft);
      session.addCell(cancelled);
      assertTrue(session.checkingLevelRange());
      assertTrue(writes.isEmpty());
      session.cancel();
      assertFalse(session.checkingLevelRange());
      session.beginDrawing(draft);
      session.addCell(kept);
      assertTrue(session.checkingLevelRange());
      assertTrue(writes.isEmpty());
    });
    assertEquals(List.of(kept), written.get(5, TimeUnit.SECONDS));
    edt(() -> assertEquals(List.of(List.of(kept)), writes));
  }

  @Test
  void aFailedLevelWriteStaysInThePromptUntilTheBuilderActs() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var written = new ArrayList<Point>();
      var first = new AtomicBoolean(true);
      String refusal = "The design changed. The edit to grade wasn’t saved.";
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Pick pad level",
              "Pad level",
              true,
              new ToolClient.Sequence(1, 1, false),
              List.of(),
              (points, done) -> {
                if (first.getAndSet(false)) done.accept(refusal);
                else {
                  written.add(points.getFirst());
                  done.accept(null);
                }
              }));
      session.addCell(new Point(4, -61, 6));
      var prompt = new DrawingPrompt();
      prompt.update(session, false, true);
      prompt.pointerLevel(-60L);
      assertEquals(refusal, session.drawingError());
      assertTrue(prompt.getAccessibleContext().getAccessibleDescription().contains(refusal));
      assertTrue(written.isEmpty());
      assertNotNull(session.hostDraft());

      session.addCell(new Point(4, -60, 6));
      assertEquals(List.of(new Point(4, -60, 6)), written);
      assertNull(session.drawingError());
      assertNull(session.hostDraft());
    });
  }

  @Test
  void aNewPadsLevelStepIsJudgedByItsFootprintAndNeverWritesAnUnreachableLevel() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var kept = new ArrayList<List<Point>>();
      var asked = new ArrayList<Contributions.Footprint>();
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Add pad",
              "",
              false,
              new ToolClient.Box(),
              List.of(),
              (points, level, done) -> {
                kept.add(points);
                done.accept(null);
              },
              null,
              "Add pad",
              new ToolSession.Footprint(
                  new ToolSession.FootprintLevel(
                      "Pad level",
                      MemberType.NUMBER,
                      new org.assemblyengine.studio.serve.MemberValue.NumberValue("-58.9"),
                      footprint -> {
                        asked.add(footprint.orElseThrow());
                        return Optional.of(new Contributions.LevelRange(-61, -59));
                      }),
                  null),
              null));
      session.addCell(new Point(6, -61, 2));
      assertNull(session.levelRangeText(), "No footprint yet, so nothing to ask about");
      session.oppositeCorner(new Point(1, -61, 8));
      assertEquals("Reachable levels: -61 to -59", session.levelRangeText());
      assertEquals(new Contributions.Footprint(1, 2, 6, 8), asked.getLast());

      session.commit();

      assertTrue(kept.isEmpty(), "The default level must not be rounded into range");
      assertEquals(
          "Level -58.9 can’t be reached. Reachable levels: -61 to -59.", session.drawingError());
      session.addCell(new Point(3, -60, 4));
      assertNull(session.drawingError());
      session.commit();
      assertEquals(1, kept.size());
    });
  }

  @Test
  void anUncheckedFootprintRechecksTheSameDraftWhenSettingsArrive() throws Exception {
    var unchecked = new Contributions.UncheckedLevel("Protections are unavailable.");
    var restricted = new Contributions.LevelRange(1, 4);
    var answer = new AtomicReference<Contributions.ReachableLevels>(unchecked);
    var checked = new CountDownLatch(1);
    var written = new ArrayList<MemberValue>();
    var fill = new Point(2, 5, 3);
    edt(() -> {
      var level =
          new ToolSession.FootprintLevel(
              "Pad level", MemberType.INTEGER, null, corners -> Optional.ofNullable(answer.get()));
      var draft =
          new ToolSession.HostDraft(
              "Add pad",
              "",
              false,
              new ToolClient.Box(),
              List.of(),
              (points, value, done) -> {
                written.add(value);
                done.accept(null);
              },
              null,
              "Add pad",
              new ToolSession.Footprint(level, null),
              null);
      session.beginDrawing(draft);
      session.addCell(new Point(1, 5, 2));
      session.oppositeCorner(new Point(3, 5, 4));
      session.addCell(fill);
      assertEquals(Optional.of(unchecked), session.levelRange());
      assertFalse(session.checkingLevelRange());
      answer.set(null);
      session.refreshLevelRange();
      assertTrue(session.checkingLevelRange());
      session.commit();
      assertTrue(written.isEmpty());
      assertSame(draft, session.hostDraft());
      assertEquals(fill, session.levelPick());
      session.onChange(() -> {
        if (!session.checkingLevelRange()) checked.countDown();
      });
      answer.set(restricted);
    });
    assertTrue(checked.await(5, TimeUnit.SECONDS), "The refreshed footprint did not publish");
    edt(() -> {
      assertEquals(Optional.of(restricted), session.levelRange());
      session.commit();
      assertTrue(written.isEmpty());
      assertEquals("Level 5 can’t be reached. Reachable levels: 1 to 4.", session.drawingError());
      session.addCell(new Point(2, 4, 3));
      session.commit();
      assertEquals(List.of(new MemberValue.IntegerValue(4)), written);
    });
  }

  @Test
  void aRetiredFootprintCheckCannotCompleteItsReplacement() throws Exception {
    var previous = new Contributions.Footprint(1, 2, 3, 4);
    var replacement = new Contributions.Footprint(1, 2, 5, 6);
    var current = new Contributions.LevelRange(1, 4);
    var withdrawn = new Contributions.LevelRange(1, 5);
    var completed = new CompletableFuture<Optional<Contributions.ReachableLevels>>();
    edt(() -> {
      var check = new LevelRangeCheck(completed::complete);
      var switchFootprint = new AtomicBoolean();
      var replacementReady = new AtomicBoolean();
      check.begin(
          corners -> {
            assertEquals(Optional.of(previous), corners);
            if (!switchFootprint.get()) return Optional.empty();
            check.begin(
                next -> {
                  assertEquals(Optional.of(replacement), next);
                  return replacementReady.get() ? Optional.of(current) : Optional.empty();
                },
                Optional.of(replacement));
            replacementReady.set(true);
            return Optional.of(withdrawn);
          },
          Optional.of(previous));
      switchFootprint.set(true);
    });
    assertEquals(Optional.of(current), completed.get(5, TimeUnit.SECONDS));
  }

  @Test
  void resizingGoingBackAndClosingCancelOnlyTheFootprintBeingChecked() throws Exception {
    var cancelled = new ArrayList<Contributions.Footprint>();
    ToolSession.LevelReach waiting =
        new ToolSession.LevelReach() {
          @Override
          public Optional<Contributions.ReachableLevels> of(
              Optional<Contributions.Footprint> corners) {
            return Optional.empty();
          }

          @Override
          public void cancel(Optional<Contributions.Footprint> corners) {
            cancelled.add(corners.orElseThrow());
          }
        };
    edt(() -> {
      var level =
          new ToolSession.FootprintLevel(
              "Pad level", MemberType.INTEGER, new MemberValue.IntegerValue(5), waiting);
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Add pad",
              "",
              false,
              new ToolClient.Box(),
              List.of(),
              (points, value, done) -> {
                throw new AssertionError("Level is still being checked");
              },
              null,
              "Add pad",
              new ToolSession.Footprint(level, null),
              null));
      session.addCell(new Point(1, 5, 2));
      session.oppositeCorner(new Point(3, 5, 4));
      assertTrue(session.checkingLevelRange());
      assertEquals("Wait for the level check to finish.", session.unavailableReason("commit"));
      assertTrue(session.setBoxDimensions(4, 5));
      session.removeCell();
      assertFalse(session.checkingLevelRange());
      session.oppositeCorner(new Point(9, 5, 9));
      session.cancel();
      assertFalse(session.checkingLevelRange());
      assertEquals(
          List.of(
              new Contributions.Footprint(1, 2, 3, 4),
              new Contributions.Footprint(1, 2, 4, 6),
              new Contributions.Footprint(1, 2, 9, 9)),
          cancelled);
    });
  }

  @Test
  void untouchedHeightIsWrittenOnTheFirstFinish() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var kept = new ArrayList<List<Point>>();
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Add area",
              new ToolClient.Box(),
              List.of(),
              (points, done) -> {
                kept.add(points);
                done.accept(null);
              }));
      session.addCell(new Point(1, -60, 3));
      session.oppositeCorner(new Point(7, -60, 9));
      var prompt = new DrawingPrompt();
      prompt.update(session, false, false);
      assertEquals(
          "Step 3 of 3 · Change height · Add area",
          prompt.getAccessibleContext().getAccessibleName());
      assertTrue(
          prompt.getAccessibleContext().getAccessibleDescription().contains("Box top Y -52"));
      session.commit();
      assertEquals(List.of(List.of(new Point(1, -64, 3), new Point(7, -52, 9))), kept);
      assertNull(session.hostDraft());
    });
  }

  @Test
  void aFinishedJobsCancelIsNotLeftHiddenInThePrompt() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var prompt = new DrawingPrompt();
      prompt.commands(id -> null, id -> {});
      prompt.externalNotice(new ToolSession.Notice("Running the solve.", null, "tools.cancel-job"));
      prompt.update(session, false, false);
      assertEquals(1, buttonsLabelled(prompt, "Cancel tool job"));
      // The job ends and the builder starts drawing: Cancel is the prompt's own.
      prompt.externalNotice(null);
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Add area", new ToolClient.Box(), List.of(), (points, done) -> done.accept(null)));
      prompt.update(session, false, false);
      assertEquals(0, buttonsLabelled(prompt, "Cancel tool job"));
      assertEquals(1, buttonsLabelled(prompt, "Cancel"));
    });
  }

  private static int buttonsLabelled(Container root, String label) {
    int found = 0;
    for (var child : root.getComponents()) {
      if (child instanceof AbstractButton button && label.equals(button.getText())) found++;
      if (child instanceof Container nested) found += buttonsLabelled(nested, label);
    }
    return found;
  }

  @BeforeEach
  void create() throws Exception {
    edt(() -> {
      channel = new Channel();
      host = new Host();
      session = new ToolSession(channel, host);
      session.onChange(() -> {
        assertTrue(SwingUtilities.isEventDispatchThread());
        changes++;
      });
    });
  }

  @AfterEach
  void dispose() throws Exception {
    edt(() -> session.close());
  }

  @Test
  void recordedLifecycleAppliesOnlyTheCommitEditOnceThroughTheHost() throws Exception {
    edt(() -> {
      session.close();
      var recording = new RecordedServe(root().resolve("demo/serve"));
      session = new ToolSession(recording, host);
      var info = new ToolClient(recording).list().getNow(null).getFirst();
      session.begin(info, TARGET);
      assertEquals("1", session.session());
      assertEquals(2, session.handles().size());
      recording.replay("ae/tool/preview");
      assertEquals(new Point(3000, 5000, 10000), session.handles().getFirst().position());
      assertTrue(host.applied.isEmpty());
      session.insert("corner", 1, new Point(2000, 5000, 6000));
      assertEquals(2, session.handles().size());
      session.remove("corner", 1);
      assertEquals(1, session.handles().size());
      session.commit();
      assertNull(session.session());
      assertNull(session.tool());
      assertFalse(session.busy());
      assertEquals(1, host.applied.size());
      var file =
          assertInstanceOf(
              WorkspaceEdit.FileEdit.class, host.applied.getFirst().changes().getFirst());
      assertEquals("file:///site/ends.ae", file.uri());
      assertEquals(1, file.edits().size());
      assertTrue(file.edits().getFirst().newText().startsWith("abutment west_abut"));
    });
  }

  @Test
  void pendingAndActiveToolsExcludeOtherStartsAndJobsAndCanBeCancelled() throws Exception {
    edt(() -> {
      session.begin(TOOL, TARGET);
      assertTrue(session.busy());
      assertSame(TOOL, session.tool());
      assertNotNull(session.unavailableReason("scratch"));
      assertNull(session.unavailableReason("cancel"));
      session.begin(TOOL, TARGET);
      session.scratch(TOOL, "ends.ae", "abutment", "new_end", null);
      session.runJob(SOLVER, JOB_TARGET);
      assertEquals(1, channel.requests.size());
      assertTrue(session.message().contains("cancel"));
      channel.reply("ae/tool/begin", BEGUN);
      assertFalse(session.busy());
      session.begin(TOOL, TARGET);
      session.runJob(SOLVER, JOB_TARGET);
      assertEquals(1, channel.requests.size());
      session.cancel();
      assertTrue(session.busy());
      channel.reply("ae/tool/cancel", null);
      assertFalse(session.busy());
      assertNull(session.tool());
      assertTrue(session.handles().isEmpty());
      assertNull(session.unavailableReason("begin"));
      assertNotNull(session.unavailableReason("move"));
    });
  }

  @Test
  void scratchCarriesThePinnedSnapshotAndAlsoChecksItsBaseline() throws Exception {
    edt(() -> {
      session.scratch(TOOL, "ends.ae", "abutment", "new_end", "0".repeat(64));
      var params = channel.pending("ae/tool/scratch").params();
      assertEquals("0".repeat(64), params.get("snapshot"));
      assertEquals("new_end", params.get("name"));
      channel.reply("ae/tool/scratch", BEGUN);
      host.text = "changed";
      session.commit();
      assertEquals(0, channel.count("ae/tool/commit"));
      channel.reply("ae/tool/cancel", null);
      assertEquals("The design changed. The tool edit was not applied.", session.message());
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void changedTextBeforeCommitCancelsWithoutRequestingOrApplyingAnEdit() throws Exception {
    edt(() -> {
      begin();
      host.text = "changed";
      session.commit();
      assertEquals(0, channel.count("ae/tool/commit"));
      assertEquals(1, channel.count("ae/tool/cancel"));
      channel.reply("ae/tool/cancel", null);
      assertNull(session.session());
      assertTrue(host.applied.isEmpty());
      assertEquals("The design changed. The tool edit was not applied.", session.message());
    });
  }

  @Test
  void changedTextDuringCommitRejectsTheReturnedEditAndEndsTheSession() throws Exception {
    edt(() -> {
      begin();
      session.commit();
      assertTrue(session.busy());
      host.text = "changed while waiting";
      channel.reply("ae/tool/commit", COMMITTED);
      assertNull(session.session());
      assertFalse(session.busy());
      assertTrue(host.applied.isEmpty());
      assertEquals("The design changed. The tool edit was not applied.", session.message());
      assertNull(session.unavailableReason("begin"));
    });
  }

  @Test
  void hostOwnsCompletionAndItsRefusalIsNotReportedAsAnAppliedEdit() throws Exception {
    edt(() -> {
      var finishes = new ArrayList<Boolean>();
      session.onFinished((points, edited) -> finishes.add(edited));
      begin();
      host.hold = true;
      session.commit();
      channel.reply("ae/tool/commit", COMMITTED);
      assertEquals(1, host.applied.size());
      assertTrue(session.busy());
      assertNotNull(session.unavailableReason("begin"));
      assertNotNull(session.unavailableReason("cancel"));
      assertTrue(finishes.isEmpty());
      host.completion.accept("Edit refused by workspace.");
      assertFalse(session.busy());
      assertEquals("Edit refused by workspace.", session.message());
      host.completion.accept(null);
      assertEquals("Edit refused by workspace.", session.message());
      assertTrue(finishes.isEmpty());
    });
  }

  @Test
  void cancellingAPendingHandleCommitDiscardsItsLateSuccess() throws Exception {
    edt(() -> {
      var finishes = new ArrayList<Boolean>();
      session.onFinished((points, edited) -> finishes.add(edited));
      begin();
      session.commit();
      session.cancel();
      channel.reply("ae/tool/commit", COMMITTED);
      channel.reply("ae/tool/cancel", null);
      assertTrue(host.applied.isEmpty());
      assertTrue(finishes.isEmpty());
    });
  }

  @Test
  void aConnectionChangeBeforeTheEditorHandoffKeepsTheUnappliedDraft() throws Exception {
    var point = new Point(1000, 5000, 1000);
    edt(() -> {
      session.onChange(() -> {
        if ("Saving the edit to ends.ae…".equals(session.message())) channel.generation++;
      });

      handoffDrawing(point);

      assertTrue(host.applied.isEmpty());
      assertFalse(session.busy());
      assertEquals(List.of(point), session.drawing());
      assertTrue(session.canRetry());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void reconnectingAfterTheBufferChangesStillFinishesTheDrawing(boolean reportsGeneration)
      throws Exception {
    var point = new Point(1000, 5000, 1000);
    edt(() -> {
      var finishes = new ArrayList<List<Point>>();
      session.onFinished((points, edited) -> {
        assertTrue(edited);
        finishes.add(points);
      });
      handoffDrawing(point);
      long owner = session.ownership();
      host.text = "applied drawing";

      if (reportsGeneration) channel.generation++;
      session.connectionChanged(ToolSession.CONNECTION_CHANGED);

      assertTrue(session.busy());
      assertNull(session.session(), "the engine has already finished");
      assertEquals(owner, session.ownership(), "the drawing still owns its finish context");
      assertFalse(session.canRetry());
      for (String action : List.of("begin", "scratch", "switch", "cancel", "commit", "job")) {
        assertNotNull(session.unavailableReason(action), action);
      }
      host.completion.accept(null);

      assertEquals(List.of(List.of(point)), finishes);
      assertFalse(session.canRetry());
      assertFalse(session.busy());
      assertNull(session.tool());
      assertTrue(session.drawing().isEmpty());
      assertEquals(1, host.applied.size());
      assertEquals(0, channel.count("ae/tool/cancel"));
    });
  }

  @Test
  void aRepeatedEditorCallbackCannotFinishTwiceOrEndAReplacementTool() throws Exception {
    edt(() -> {
      var finishes = new ArrayList<Boolean>();
      begin();
      long original = session.ownership();
      session.onFinished((points, edited) -> {
        assertEquals(original, session.ownership());
        finishes.add(edited);
        if (finishes.size() == 1) host.completion.accept(null);
      });
      host.hold = true;
      session.commit();
      channel.reply("ae/tool/commit", COMMITTED);
      var completeOldEdit = host.completion;
      host.text = "applied";

      channel.generation++;
      session.connectionChanged("Engine restarted.");
      completeOldEdit.accept(null);
      begin();
      long replacement = session.ownership();
      completeOldEdit.accept(null);

      assertEquals(List.of(true), finishes);
      assertEquals(replacement, session.ownership());
      assertSame(TOOL, session.tool());
      assertFalse(session.busy());
    });
  }

  @ParameterizedTest(name = "Generation changes: {0}, host reports it before refusal: {1}")
  @CsvSource({"true, true", "true, false", "false, true"})
  void aRefusedEditorApplyKeepsTheDrawingForRetryOnTheReplacement(
      boolean generationChanges, boolean hostReports) throws Exception {
    var point = new Point(1000, 5000, 1000);
    edt(() -> {
      var finishes = new ArrayList<Boolean>();
      session.onFinished((points, edited) -> finishes.add(edited));
      handoffDrawing(point);
      host.text = "changed while waiting";
      if (generationChanges) channel.generation++;
      if (hostReports) session.connectionChanged(ToolSession.CONNECTION_CHANGED);
      String refusal = "The design changed before the editor could apply the edit.";

      host.completion.accept(refusal);
      if (!hostReports) session.connectionChanged(ToolSession.CONNECTION_CHANGED);

      assertFalse(session.busy());
      assertNull(session.session());
      assertTrue(finishes.isEmpty());
      assertEquals(List.of(point), session.drawing());
      assertTrue(session.canRetry());
      assertEquals(refusal, session.notice().details());
      assertEquals(1, channel.count("ae/tool/begin"));
      session.retry();
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(List.of(point), session.drawing());
      assertEquals(2, channel.count("ae/tool/begin"));
      assertEquals(1, channel.count("ae/tool/commit"));
      assertEquals(0, channel.count("ae/tool/cancel"));
    });
  }

  @ParameterizedTest(name = "Generation changes: {0}, host reports it before refusal: {1}")
  @CsvSource({"true, true", "true, false", "false, true"})
  void aRefusedEditorApplyRechecksPreviewSupportBeforeReopening(
      boolean generationChanges, boolean hostReports) throws Exception {
    edt(() -> {
      beginSequence();
      session.addCell(POINT);
      session.addCell(POINT);
      session.choosePointHeight(1, POINT.y());
      host.hold = true;
      session.commit();
      channel.reply("ae/tool/gesture", preview(session.session(), POINT));
      channel.reply("ae/tool/commit", COMMITTED);
      if (generationChanges) channel.generation++;
      if (hostReports) session.connectionChanged(ToolSession.CONNECTION_CHANGED);
      host.completion.accept("Edit refused by workspace.");

      session.retry();
      assertEquals(1, channel.count("ae/tool/list"));
      if (!hostReports) session.connectionChanged(ToolSession.CONNECTION_CHANGED);
      channel.reply("ae/tool/list", sequenceDeclaration(false));
      assertEquals(1, channel.count("ae/tool/begin"));
      assertEquals(1, channel.count(PREVIEW_SEQUENCE));
      assertEquals(1, channel.count("ae/tool/gesture"));
      assertEquals(1, channel.count("ae/tool/commit"));
      assertNull(session.session());
      assertTrue(session.canRetry());
      assertTrue(session.drawingError().contains("explicit heights"));
      assertEquals(List.of(POINT, POINT), session.drawing());

      channel.reply(PREVIEW_SEQUENCE, preview("Old connection"));
      session.retry();
      channel.reply("ae/tool/list", sequenceDeclaration(true));
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(
          List.of(1L),
          Json.object(channel.pending(PREVIEW_SEQUENCE).params().get("gesture"))
              .get("explicitHeights"));
    });
  }

  @Test
  void aDrawingFinishListenerCanStartOnTheReplacementWithTheOldContextStillAvailable()
      throws Exception {
    var point = new Point(1000, 5000, 1000);
    edt(() -> {
      handoffDrawing(point);
      long owner = session.ownership();
      session.onFinished((points, edited) -> {
        assertTrue(edited);
        assertEquals(List.of(point), points);
        assertEquals(owner, session.ownership());
        channel.generation++;
        session.connectionChanged(ToolSession.CONNECTION_CHANGED);
        assertFalse(session.canRetry());
        begin();
      });
      host.text = "applied drawing";

      host.completion.accept(null);

      assertSame(TOOL, session.tool());
      assertNotEquals(owner, session.ownership());
      assertTrue(session.drawing().isEmpty());
      assertFalse(session.busy());
      assertEquals(2, channel.count("ae/tool/begin"));
    });
  }

  @Test
  void closingWhileTheEditorOwnsTheApplyIgnoresItsDeferredCompletion() throws Exception {
    var finishes = new ArrayList<Boolean>();
    edt(() -> {
      session.onFinished((points, edited) -> finishes.add(edited));
      handoffDrawing(new Point(1000, 5000, 1000));
      host.text = "applied drawing";
      session.close();
    });
    int beforeCompletion = changes;
    host.completion.accept(null);
    edt(() -> {
      assertEquals(beforeCompletion, changes);
      assertTrue(finishes.isEmpty());
      assertFalse(session.busy());
      assertFalse(session.canRetry());
      assertNull(session.tool());
      assertEquals(0, channel.count("ae/tool/cancel"));
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aFinishListenerCanReplaceTheConnectionAndStartAnotherTool(boolean editsDesign)
      throws Exception {
    edt(() -> {
      begin();
      host.editsDesign = editsDesign;
      host.hold = editsDesign;
      session.onFinished((points, edited) -> {
        assertTrue(points.isEmpty());
        assertEquals(editsDesign, edited);
        channel.generation++;
        session.connectionChanged("Engine restarted.");
        begin();
      });
      session.commit();
      channel.reply("ae/tool/commit", COMMITTED);
      if (editsDesign) {
        host.text = "applied";
        host.completion.accept(null);
      } else {
        assertTrue(host.applied.isEmpty());
      }
      assertEquals(2, channel.count("ae/tool/begin"));
      assertSame(TOOL, session.tool());
      assertFalse(session.busy());
    });
  }

  @Test
  void movesConstrainImmediatelyCoalesceByPointAndFlushBeforeCommit() throws Exception {
    edt(() -> {
      begin();
      session.move("corner", 0, new Point(3250, 9999, 999999));
      assertEquals(new Point(3500, 5000, 20000), session.handles().getFirst().position());
      session.move("corner", 0, new Point(4250, -1, 10500));
      session.move("corner", 1, new Point(-250, 123, -750));
      assertEquals(0, channel.notifications.size());
      session.commit();
      assertEquals(2, channel.notifications.size());
      assertEquals(
          List.of(4500L, 5000L, 10500L), channel.notifications.getFirst().params().get("position"));
      assertEquals(
          List.of(0L, 5000L, -500L), channel.notifications.getLast().params().get("position"));
      assertNotEquals(
          channel.notifications.getFirst().key(), channel.notifications.getLast().key());
      assertEquals(
          List.of("ae/tool/begin", "ae/tool/move", "ae/tool/move", "ae/tool/commit"),
          channel.order);
      channel.reply("ae/tool/commit", COMMITTED);
      assertEquals(1, host.applied.size());
    });
  }

  @Test
  void theSwingTimerSendsAMoveWithoutRequiringAnotherGesture() throws Exception {
    var sent = new CountDownLatch(1);
    edt(() -> {
      begin();
      channel.notified = sent;
      session.move("corner", 0, new Point(3500, 5000, 10000));
      session.move("corner", 0, new Point(4500, 5000, 10000));
    });
    assertTrue(sent.await(5, TimeUnit.SECONDS), "The move timer did not flush");
    edt(() -> {
      assertEquals(1, channel.notifications.size());
      assertEquals(
          List.of(4500L, 5000L, 10000L), channel.notifications.getFirst().params().get("position"));
    });
  }

  @Test
  void oldPreviewsCannotOverwriteTheLatestLocalIntentBeforeItsExactAcknowledgement()
      throws Exception {
    var sent = new CountDownLatch(1);
    edt(() -> {
      channel.notified = sent;
      begin();
      session.move("corner", 0, new Point(3500, 5000, 10000));
      channel.emit("ae/tool/preview", preview("1", new Point(3000, 5000, 10000)));
      assertEquals(3500, session.handles().getFirst().position().x());
      session.move("corner", 0, new Point(4500, 5000, 10000));
      channel.emit("ae/tool/preview", preview("1", new Point(3500, 5000, 10000)));
      assertEquals(4500, session.handles().getFirst().position().x());
      channel.emit("ae/tool/preview", preview("2", new Point(1000, 5000, 10000)));
      assertEquals(4500, session.handles().getFirst().position().x());
      channel.emit("ae/tool/preview", preview("1", new Point(4500, 5000, 10000)));
      channel.emit("ae/tool/preview", preview("1", new Point(3000, 5000, 10000)));
      assertEquals(4500, session.handles().getFirst().position().x());
    });
    assertTrue(sent.await(5, TimeUnit.SECONDS), "The pending move did not flush");
    edt(() -> {
      channel.emit("ae/tool/preview", preview("1", new Point(4500, 5000, 10000)));
      channel.emit("ae/tool/preview", preview("1", new Point(5000, 5000, 10000)));
      assertEquals(5000, session.handles().getFirst().position().x());
      assertTrue(host.applied.isEmpty());
    });
  }

  // Plants: ignoring the lines of a gesture's reply, or clearing them for a reply that has none,
  // loses them. Taking lines only from a preview the session shows misses the change during the
  // commit, since a line is not sent again, and leaving that change unannounced keeps the old note.
  @Test
  void rangeLinesFollowEveryReplyOfThisSessionThatSendsThem() throws Exception {
    edt(() -> {
      var line = Map.of("range", "station", "start", 0L, "cells", List.of(List.of(1L, 2L, 3L)));
      var shown = Map.<String, Object>of("lines", List.of(line));
      var none = Map.<String, Object>of("lines", List.of());
      beginGestures(shown);
      assertEquals(List.of("station"), session.rangeLines());

      session.insert("corner", 1, new Point(2000, 5000, 6000));
      replyHandled("ae/tool/insert", Map.of());
      assertEquals(List.of("station"), session.rangeLines());
      session.insert("corner", 1, new Point(2000, 5000, 6000));
      replyHandled("ae/tool/insert", none);
      assertEquals(List.of(), session.rangeLines());
      session.remove("corner", 1);
      replyHandled("ae/tool/remove", shown);
      assertEquals(List.of("station"), session.rangeLines());

      session.pick("targets", List.of("a"));
      replyInputChanged("ae/tool/pick", Map.of());
      assertEquals(List.of("station"), session.rangeLines());
      session.pick("targets", List.of("a"));
      replyInputChanged("ae/tool/pick", none);
      assertEquals(List.of(), session.rangeLines());
      session.range("station", "0", "1");
      replyInputChanged("ae/tool/range", shown);
      assertEquals(List.of("station"), session.rangeLines());

      var unchanged = preview("1", new Point(3000, 5000, 10000));
      channel.emit("ae/tool/preview", unchanged);
      assertEquals(List.of("station"), session.rangeLines());

      // A preview that arrives while the commit is out is not shown. Its lines still count.
      session.commit();
      channel.pending("ae/tool/commit");
      var moved = new LinkedHashMap<>(preview("1", new Point(3000, 5000, 10000)));
      moved.put(
          "lines", List.of(line, Map.of("range", "cant", "start", 0L, "cells", line.get("cells"))));
      int before = changes;
      channel.emit("ae/tool/preview", moved);
      assertEquals(List.of("station", "cant"), session.rangeLines());
      assertEquals(before + 1, changes);

      var other = new LinkedHashMap<>(preview("2", new Point(3000, 5000, 10000)));
      other.put("lines", List.of());
      channel.emit("ae/tool/preview", other);
      assertEquals(List.of("station", "cant"), session.rangeLines());

      var gone = new LinkedHashMap<>(preview("1", new Point(3000, 5000, 10000)));
      gone.put("lines", List.of());
      channel.emit("ae/tool/preview", gone);
      assertEquals(List.of(), session.rangeLines());
    });
  }

  // Plant: matching the session id alone takes a preview that another connection sent, which
  // numbers its sessions from the start again.
  @Test
  void aPreviewFromAReplacedConnectionIsDroppedBeforeTheHostReportsIt() throws Exception {
    edt(() -> {
      begin();
      var position = session.handles().getFirst().position();
      int before = changes;
      channel.generation = 1;
      var late = new LinkedHashMap<>(preview("1", new Point(3500, 5000, 10000)));
      late.put(
          "lines",
          List.of(Map.of("range", "station", "start", 0L, "cells", List.of(List.of(1L, 2L, 3L)))));
      channel.emit("ae/tool/preview", late);
      assertEquals(position, session.handles().getFirst().position());
      assertEquals(List.of(), session.rangeLines());
      assertEquals(before, changes);
    });
  }

  @Test
  void insertAndRemoveFlushMovesAndTheirRepliesReplaceRenumberedHandles() throws Exception {
    edt(() -> {
      begin();
      session.move("corner", 0, new Point(3500, 5000, 10000));
      session.insert("corner", 1, new Point(2000, 5000, 6000));
      assertTrue(session.busy());
      assertEquals(List.of("ae/tool/begin", "ae/tool/move", "ae/tool/insert"), channel.order);
      channel.emit("ae/tool/preview", preview("1", new Point(1000, 5000, 10000)));
      assertEquals(3500, session.handles().getFirst().position().x());
      channel.reply(
          "ae/tool/insert", recorded("tool.jsonl", "method", "ae/tool/insert").get("result"));
      assertEquals(2000, session.handles().getFirst().position().x());
      session.move("corner", 0, new Point(4500, 5000, 10000));
      session.remove("corner", 1);
      assertEquals("ae/tool/move", channel.order.get(channel.order.size() - 2));
      assertEquals("ae/tool/remove", channel.order.getLast());
      assertNotEquals(
          channel.notifications.getFirst().key(), channel.notifications.getLast().key());
      channel.reply(
          "ae/tool/remove", recorded("tool.jsonl", "method", "ae/tool/remove").get("result"));
      assertEquals(1, session.handles().size());
      assertFalse(session.busy());
    });
  }

  @Test
  void unavailableMovesRemainQueuedAndCannotAccidentallyCommitTheOldRemotePosition()
      throws Exception {
    edt(() -> {
      begin();
      channel.ready = false;
      session.move("corner", 0, new Point(3500, 5000, 10000));
      session.commit();
      assertEquals(0, channel.count("ae/tool/commit"));
      assertEquals(3500, session.handles().getFirst().position().x());
      assertNotNull(session.notice());
      channel.ready = true;
      session.commit();
      assertEquals(1, channel.notifications.size());
      assertEquals(1, channel.count("ae/tool/commit"));
    });
  }

  @Test
  void cancelFlushesPendingMovesAndIgnoresInFlightStructuralReplies() throws Exception {
    edt(() -> {
      begin();
      session.move("corner", 0, new Point(3500, 5000, 10000));
      session.remove("corner", 1);
      session.cancel();
      channel.reply("ae/tool/cancel", null);
      channel.reply(
          "ae/tool/remove", recorded("tool.jsonl", "method", "ae/tool/remove").get("result"));
      assertNull(session.tool());
      assertTrue(session.handles().isEmpty());
      assertEquals("Tool cancelled.", session.message());
      session.begin(TOOL, TARGET);
      channel.reply("ae/tool/begin", BEGUN);
      session.move("corner", 0, new Point(4500, 5000, 10000));
      session.cancel();
      assertEquals("ae/tool/move", channel.order.get(channel.order.size() - 2));
      assertEquals("ae/tool/cancel", channel.order.getLast());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void switchingToolsCancelsOnlyOnTheSameHost(boolean hostDisconnects) throws Exception {
    edt(() -> {
      begin();
      var old = session.session();
      session.onChange(() -> {
        if (hostDisconnects && "Cancelling tool…".equals(session.message()))
          session.connectionChanged(ToolSession.CONNECTION_CHANGED);
      });

      session.switchTool(this::begin);

      assertNull(session.session());
      assertEquals(1, channel.count("ae/tool/begin"));
      if (hostDisconnects) {
        assertEquals(0, channel.count("ae/tool/cancel"));
        assertEquals(ToolSession.CONNECTION_CHANGED, session.message());
      } else {
        assertEquals(old, channel.pending("ae/tool/cancel").params().get("session"));
        channel.reply("ae/tool/cancel", null);
        assertEquals(2, channel.count("ae/tool/begin"));
        assertNotNull(session.session());
      }
    });
  }

  // The engine keeps one session open and refuses a second with "Session open".
  @Test
  void aStartAfterACancelledOneWaitsUntilTheEngineHasClosedIt() throws Exception {
    edt(() -> {
      session.begin(TOOL, TARGET);
      session.cancel();
      session.begin(TOOL, TARGET);
      assertEquals(1, channel.count("ae/tool/begin"), "the engine has not answered the first");
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(1, channel.count("ae/tool/cancel"));
      assertNull(session.session());
      assertEquals(1, channel.count("ae/tool/begin"), "the first is still open");
      channel.reply("ae/tool/cancel", null);
    });
    edt(() -> {
      assertEquals(2, channel.count("ae/tool/begin"));
      var newer = new LinkedHashMap<>(Json.object(BEGUN));
      newer.put("session", "2");
      channel.reply("ae/tool/begin", newer);
      assertEquals("2", session.session());
      assertEquals(1, channel.count("ae/tool/cancel"));
    });
  }

  @Test
  void aStartCancelledWhileItWaitsIsNeverSent() throws Exception {
    edt(() -> {
      session.begin(TOOL, TARGET);
      for (int again = 0; again < 3; again++) {
        session.cancel();
        session.begin(TOOL, TARGET);
      }
      channel.reply("ae/tool/begin", BEGUN);
      channel.reply("ae/tool/cancel", null);
    });
    for (int pass = 0; pass < 5; pass++) edt(() -> {});
    edt(() -> {
      assertEquals(2, channel.count("ae/tool/begin"), "only the first and the last are sent");
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals("1", session.session());
    });
  }

  @Test
  void aStartStillOpensWhenTheEngineRefusesToCloseTheCancelledOne() throws Exception {
    edt(() -> {
      session.begin(TOOL, TARGET);
      session.cancel();
      session.begin(TOOL, TARGET);
      channel.reply("ae/tool/begin", BEGUN);
      channel
          .pending("ae/tool/cancel")
          .reply()
          .completeExceptionally(new IllegalStateException("refused"));
    });
    edt(() -> {
      assertEquals(2, channel.count("ae/tool/begin"));
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals("1", session.session());
    });
  }

  @Test
  void aStartAfterACancelledOneThatWasRefusedStillOpens() throws Exception {
    edt(() -> {
      session.begin(TOOL, TARGET);
      session.cancel();
      session.begin(TOOL, TARGET);
      channel
          .pending("ae/tool/begin")
          .reply()
          .completeExceptionally(new IllegalStateException("refused"));
    });
    edt(() -> {
      assertEquals(2, channel.count("ae/tool/begin"));
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals("1", session.session());
      assertEquals(0, channel.count("ae/tool/cancel"));
    });
  }

  @Test
  void disposeUnsubscribesAndRejectsALateSuccessfulBegin() throws Exception {
    edt(() -> {
      session.begin(TOOL, TARGET);
      int before = changes;
      session.close();
      assertEquals(0, channel.listenerCount());
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(1, channel.count("ae/tool/cancel"));
      assertNull(session.session());
      assertTrue(session.handles().isEmpty());
      assertEquals(before, changes);
      assertNotNull(session.unavailableReason("begin"));
      session.close();
      assertEquals(1, channel.count("ae/tool/cancel"));
    });
  }

  @Test
  void backgroundResponsesAndNotificationsReachListenersOnTheEdt() throws Exception {
    edt(() -> session.begin(TOOL, TARGET));
    channel.pending("ae/tool/begin").reply().complete(BEGUN);
    edt(() -> assertEquals("1", session.session()));
    channel.emit("ae/tool/preview", preview("1", new Point(3500, 5000, 10000)));
    edt(() -> {
      assertEquals(3500, session.handles().getFirst().position().x());
      assertTrue(changes >= 3);
    });
  }

  /// The channel reads notifications on its own thread. One read before a connection change but
  /// still queued for the EDT when the change is handled belongs to the old connection, even when
  /// the replacement reuses the same generation and session id.
  @Test
  void notificationsQueuedBeforeAConnectionChangeAreDroppedAfterIt() throws Exception {
    var before = new AtomicReference<Point>();
    edt(() -> {
      begin();
      before.set(session.handles().getFirst().position());
      emitOffTheEdt("ae/tool/preview", preview("1", new Point(3500, 5000, 10000)));
      emitOffTheEdt("ae/worker/stopped", stopped("exited", List.of("1"), List.of()));
      session.connectionChanged(ToolSession.CONNECTION_CHANGED);
      begin();
      assertEquals("1", session.session());
    });
    edt(() -> {
      assertEquals("1", session.session());
      assertNotNull(session.tool());
      assertEquals(before.get(), session.handles().getFirst().position());
      assertNull(session.notice());
    });
  }

  private void emitOffTheEdt(String method, Map<String, Object> params) {
    var reader = new Thread(() -> channel.emit(method, params));
    reader.start();
    try {
      reader.join();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError(interrupted);
    }
  }

  @Test
  void workerStoppedUsesContractIdsAndReasonAndEndsToolAndPendingRequests() throws Exception {
    edt(() -> {
      begin();
      session.remove("corner", 1);
      channel.emit("ae/worker/stopped", stopped("unresponsive", List.of("1"), List.of()));
      assertNull(session.session());
      assertNull(session.tool());
      assertFalse(session.busy());
      assertEquals("unresponsive", session.notice().details());
      channel.reply(
          "ae/tool/remove", recorded("tool.jsonl", "method", "ae/tool/remove").get("result"));
      assertNull(session.tool());
      session.begin(TOOL, TARGET);
      channel.emit("ae/worker/stopped", stopped("exited", List.of(), List.of()));
      channel.reply("ae/tool/begin", BEGUN);
      assertNull(session.session());
      assertEquals(1, channel.count("ae/tool/cancel"));
    });
  }

  @Test
  void malformedNotificationsAndRequestFailuresSurfaceTheirReasonsWithoutInventingSuccess()
      throws Exception {
    edt(() -> {
      var finishes = new ArrayList<Boolean>();
      session.onFinished((points, edited) -> finishes.add(edited));
      session.begin(TOOL, TARGET);
      channel
          .pending("ae/tool/begin")
          .reply()
          .completeExceptionally(
              ServeError.of(-32803, "Worker stopped", Map.of("reason", "exited")));
      assertNull(session.tool());
      assertTrue(session.canRetry());
      assertFalse(session.message().contains("exited"));
      assertTrue(session.notice().details().contains("exited"));
      session.retry();
      assertEquals(2, channel.count("ae/tool/begin"));
      channel.reply("ae/tool/begin", BEGUN);
      assertTrue(session.message().isEmpty());
      channel.emit("ae/tool/preview", Map.of("session", "1"));
      assertFalse(session.message().contains("ae/tool/preview"));
      assertTrue(session.notice().details().contains("ae/tool/preview"));
      assertEquals(2, session.handles().size());
      channel.emit("ae/worker/stopped", Map.of("reason", "exited"));
      assertTrue(session.notice().details().contains("ae/worker/stopped"));
      assertFalse(session.message().contains("exited"));
      assertEquals("1", session.session());
      session.commit();
      channel
          .pending("ae/tool/commit")
          .reply()
          .completeExceptionally(ServeError.of(-32801, "Content modified", Map.of()));
      assertNull(session.tool());
      assertTrue(host.applied.isEmpty());
      assertTrue(finishes.isEmpty());
      assertEquals("The design changed. The tool edit was not applied.", session.message());
    });
  }

  @Test
  void retryReopensTheSameToolWithoutSavingAnIncompleteDraft() throws Exception {
    edt(() -> {
      var info =
          new ToolClient.ToolInfo(
              "fixture.gate",
              "box",
              List.of("abutment"),
              List.of(),
              List.of(),
              List.of(),
              Optional.of(new ToolClient.Box()));
      session.begin(info, TARGET);
      channel.reply("ae/tool/begin", BEGUN);
      var corner = new Point(1, 2, 3);
      session.addCell(corner);
      channel.emit("ae/worker/stopped", stopped("exited", List.of("1"), List.of()));
      assertEquals(List.of(corner), session.drawing());
      assertTrue(session.canRetry());

      session.retry();
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(2, channel.count("ae/tool/begin"));
      assertEquals(0, channel.count("ae/tool/gesture"));
      assertEquals(0, channel.count("ae/tool/commit"));
      assertEquals(List.of(corner), session.drawing());
      assertNotNull(session.session());
      assertNull(session.notice());
    });
  }

  @Test
  void jobsDisableToolsImmediatelyReportProgressAndExposeButNeverApplyResults() throws Exception {
    edt(() -> {
      assertEquals("No tool job is running.", session.unavailableReason("cancel-job"));
      session.runJob(SOLVER, JOB_TARGET);
      assertTrue(session.busy());
      assertEquals("Wait for the tool job to finish.", session.unavailableReason("begin"));
      for (String operation :
          List.of("scratch", "move", "insert", "remove", "commit", "cancel", "job"))
        assertNotNull(session.unavailableReason(operation));
      assertNull(session.unavailableReason("cancel-job"));
      session.begin(TOOL, TARGET);
      assertEquals(0, channel.count("ae/tool/begin"));
      channel.reply("ae/job/start", STARTED);
      assertEquals(JOB, session.job());
      assertEquals(1, channel.count("ae/job/result"));
      channel.emit("ae/job/progress", Map.of("job", JOB, "done", 4L, "total", 10L));
      assertEquals("Job progress: 4 / 10.", session.message());
      var unknownTotal = new HashMap<String, Object>();
      unknownTotal.put("job", JOB);
      unknownTotal.put("done", 5L);
      unknownTotal.put("total", null);
      channel.emit("ae/job/progress", unknownTotal);
      assertEquals("Job progress: 5.", session.message());
      channel.reply("ae/job/result", RESULT);
      assertFalse(session.busy());
      assertNull(session.job());
      assertNotNull(session.jobResult());
      assertTrue(session.jobResult().edit().isPresent());
      assertTrue(host.applied.isEmpty());
      assertNull(session.unavailableReason("begin"));
      assertTrue(session.message().startsWith("Job done."));
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anUnreadableResultReleasesTheToolJobWithoutOfferingIt(boolean refused) throws Exception {
    edt(() -> {
      startJob();
      var reply = unreadableResult();
      if (refused) {
        reply.put("edit", null);
        reply.put("refused", Map.of("reason", "future_reason"));
      }
      channel.reply("ae/job/result", reply);
      assertFalse(session.jobPending(), session.message());
      assertTrue(session.message().contains("Update Studio"));
      assertNull(session.jobResult());
      assertTrue(host.applied.isEmpty());
      startJob();
      assertEquals(JOB, session.job());
    });
  }

  private static Map<String, Object> unreadableResult() {
    var reply = new LinkedHashMap<>(Json.object(RESULT));
    reply.put("edit", Map.of("documentChanges", List.of(Map.of("kind", "folder"))));
    return reply;
  }

  @Test
  void anUnreadableEditWaitsForAnOutstandingCancel() throws Exception {
    edt(() -> {
      startJob();
      session.cancelJob();
      channel.reply("ae/job/result", unreadableResult());
      assertTrue(session.jobPending());
      channel.reply("ae/job/cancel", null);
      assertFalse(session.jobPending());
      assertTrue(session.message().contains("Update Studio"));
      assertNull(session.jobResult());
    });
  }

  @Test
  void aForeignResultOrTransportFailureKeepsTheWorkerUntilStopped() throws Exception {
    edt(() -> {
      startJob();
      var foreign = unreadableResult();
      foreign.put("job", "0".repeat(64));
      channel.reply("ae/job/result", foreign);
      assertTrue(session.jobPending());
      assertNull(session.jobResult());
      session.cancelJob();
      channel.reply("ae/job/cancel", null);
      startJob();
      channel
          .pending("ae/job/result")
          .reply()
          .completeExceptionally(new IOException("Disconnected"));
      assertTrue(session.jobPending());
      assertTrue(session.message().contains("may still be running"));
    });
  }

  @Test
  void anUnknownOutcomeKeepsTheToolJobUntilStopIsConfirmed() throws Exception {
    edt(() -> {
      startJob();
      var reply = new LinkedHashMap<>(Json.object(RESULT));
      reply.put("outcome", "expired");
      reply.put("edit", null);
      channel.reply("ae/job/result", reply);
      assertTrue(session.jobPending());
      assertTrue(session.message().contains("may still be running"));
      assertNull(session.jobResult());
      assertNull(session.unavailableReason("cancel-job"));
      session.cancelJob();
      assertTrue(session.jobPending());
      channel.reply("ae/job/cancel", null);
      assertFalse(session.jobPending());
    });
  }

  @Test
  void cancellingAJobSendsTheRealRequestAndReenablesToolsAfterAcknowledgement() throws Exception {
    edt(() -> {
      startJob();
      session.cancelJob();
      assertEquals(Map.of("job", JOB), channel.pending("ae/job/cancel").params());
      assertNotNull(session.unavailableReason("begin"));
      channel.reply("ae/job/cancel", null);
      assertNull(session.job());
      assertNull(session.unavailableReason("begin"));
      assertFalse(session.busy());
      channel.reply("ae/job/result", cancelledResult());
      assertEquals(JobClient.Outcome.CANCELLED, session.jobResult().outcome());
      assertNull(session.job());
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void cancelDuringJobStartWaitsForItsIdThenCancelsAndCollectsItsResult() throws Exception {
    edt(() -> {
      session.runJob(SOLVER, JOB_TARGET);
      session.cancelJob();
      assertEquals("Wait for the tool job to stop.", session.unavailableReason("cancel-job"));
      assertEquals(0, channel.count("ae/job/cancel"));
      channel.reply("ae/job/start", STARTED);
      assertEquals(1, channel.count("ae/job/cancel"));
      assertEquals(1, channel.count("ae/job/result"));
      channel.reply("ae/job/result", cancelledResult());
      channel.reply("ae/job/cancel", null);
      assertFalse(session.busy());
      assertEquals(JobClient.Outcome.CANCELLED, session.jobResult().outcome());
    });
  }

  @Test
  void aStartListenerCanReplaceTheConnectionAndStartAnotherJob() throws Exception {
    edt(() -> {
      session.onJobStarted((start, solver) -> {
        session.onJobStarted((next, nextSolver) -> {});
        session.connectionChanged("Engine restarted.");
        session.runJob(SOLVER, JOB_TARGET);
      });
      startJob();
      assertEquals("Starting job…", session.message());
      assertTrue(session.jobPending());
      assertNull(session.job());
      assertEquals(0, channel.count("ae/job/result"));
      assertEquals(0, channel.count("ae/job/cancel"));

      channel.reply("ae/job/start", STARTED);
      channel.reply("ae/job/result", RESULT);
      assertFalse(session.jobPending());
      assertNotNull(session.jobResult());
    });
  }

  @Test
  void aStartListenerCanCloseTheSessionWithoutLeavingItBusy() throws Exception {
    edt(() -> {
      session.onJobStarted((start, solver) -> session.close());
      startJob();
      assertFalse(session.busy());
      assertEquals("Starting job…", session.message());
      assertNull(session.job());
      assertEquals(Map.of("job", JOB), channel.pending("ae/job/cancel").params());
      assertEquals(0, channel.count("ae/job/result"));
    });
  }

  @Test
  void aCancellationNoticeCannotSendACancelForAReplacementJob() throws Exception {
    edt(() -> {
      startJob();
      session.onChange(() -> {
        if (!session.message().equals("Cancelling job…")) return;
        channel.reply("ae/job/result", RESULT);
        startJob();
      });
      session.cancelJob();
      assertEquals(0, channel.count("ae/job/cancel"));
      assertEquals(JOB, session.job());
      assertEquals("Job running.", session.message());
      assertNull(session.unavailableReason("cancel-job"));
      channel.reply("ae/job/result", RESULT);
      assertNotNull(session.jobResult());
    });
  }

  @Test
  void aCancellationAcknowledgedInsideTheStartListenerReleasesTheWorker() throws Exception {
    edt(() -> {
      session.onJobStarted((start, solver) -> {
        session.cancelJob();
        channel.reply("ae/job/cancel", null);
      });
      startJob();
      assertFalse(session.jobPending());
      assertNull(session.job());
      assertEquals("Job cancelled.", session.message());
      assertEquals(1, channel.count("ae/job/cancel"));
      channel.reply("ae/job/result", cancelledResult());
      assertEquals(JobClient.Outcome.CANCELLED, session.jobResult().outcome());
    });
  }

  @Test
  void aCancellationRefusedInsideTheStartListenerKeepsItsNoticeAndCanBeRetried() throws Exception {
    edt(() -> {
      session.onJobStarted((start, solver) -> {
        session.cancelJob();
        channel
            .pending("ae/job/cancel")
            .reply()
            .completeExceptionally(new IOException("Cancel timed out"));
      });
      startJob();
      assertTrue(session.jobPending());
      assertEquals("Studio couldn’t cancel the job.", session.notice().text());
      assertEquals("tools.cancel-job", session.notice().actionId());
      session.cancelJob();
      assertEquals(2, channel.count("ae/job/cancel"));
      channel.reply("ae/job/cancel", null);
      channel.reply("ae/job/result", cancelledResult());
      assertEquals(JobClient.Outcome.CANCELLED, session.jobResult().outcome());
    });
  }

  @Test
  void aStartListenerObservesTheJobIdForWorkerStopMatching() throws Exception {
    edt(() -> {
      session.onJobStarted((start, solver) ->
          channel.emit("ae/worker/stopped", stopped("exited", List.of(), List.of())));
      startJob();
      assertEquals(JOB, session.job());
      channel.reply("ae/job/result", RESULT);
      assertNotNull(session.jobResult());
    });
  }

  @Test
  void aWorkerStopRetiresAStartThatHasNoIdYet() throws Exception {
    edt(() -> {
      session.runJob(SOLVER, JOB_TARGET);
      channel.emit("ae/worker/stopped", stopped("exited", List.of(), List.of()));
      assertFalse(session.jobPending());
      assertEquals("The job stopped.", session.notice().text());
      channel.reply("ae/job/start", STARTED);
      assertEquals(Map.of("job", JOB), channel.pending("ae/job/cancel").params());
      assertEquals(0, channel.count("ae/job/result"));
      assertEquals("exited", session.notice().details());
    });
  }

  @Test
  void aCancelledJobCanReportWhileTheHostDraftIsBeingEdited() throws Exception {
    edt(() -> {
      startJob();
      session.cancelJob();
      channel.emit("ae/job/progress", Map.of("job", JOB, "done", 4L, "total", 10L));
      assertEquals("Cancelling job…", session.message());
      channel.reply("ae/job/cancel", null);

      var draft =
          new ToolSession.HostDraft(
              "Draw a box", new ToolClient.Box(), List.of(), (points, done) -> done.accept(null));
      session.beginDrawing(draft);
      var corner = new Point(1, 2, 3);
      session.addCell(corner);
      channel.emit("ae/worker/stopped", stopped("exited", List.of(), List.of(JOB)));
      channel.reply("ae/job/result", cancelledResult());

      assertEquals(JobClient.Outcome.CANCELLED, session.jobResult().outcome());
      assertSame(draft, session.hostDraft());
      assertEquals(List.of(corner), session.drawing());
      assertNull(session.unavailableReason("place"));
      assertNotNull(session.unavailableReason("job"));
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void aNewJobSupersedesThePreviousJobsLateReportAfterCancellation() throws Exception {
    edt(() -> {
      startJob();
      session.cancelJob();
      channel.reply("ae/job/cancel", null);
      startJob();
      channel.reply("ae/job/result", cancelledResult());
      assertEquals(JOB, session.job());
      assertNull(session.jobResult());
      assertEquals("Job running.", session.message());
      channel.reply("ae/job/result", RESULT);
      assertEquals(JobClient.Outcome.DONE, session.jobResult().outcome());
    });
  }

  @Test
  void failedJobCancellationCanBeRetriedAndWorkerStopRejectsItsLateResult() throws Exception {
    edt(() -> {
      startJob();
      session.cancelJob();
      channel
          .pending("ae/job/cancel")
          .reply()
          .completeExceptionally(new IOException("Connection lost"));
      assertTrue(session.notice().details().contains("Connection lost"));
      assertNull(session.unavailableReason("cancel-job"));
      assertNotNull(session.unavailableReason("begin"));
      channel.emit("ae/worker/stopped", stopped("cancel_timeout", List.of(), List.of(JOB)));
      assertNull(session.job());
      assertFalse(session.busy());
      assertEquals("cancel_timeout", session.notice().details());
      channel.reply("ae/job/result", RESULT);
      assertNull(session.jobResult());
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void failedAndDisposedJobStartsCannotLeaveTheUiBusyOrAnUnownedJobRunning() throws Exception {
    edt(() -> {
      session.runJob(SOLVER, JOB_TARGET);
      channel
          .pending("ae/job/start")
          .reply()
          .completeExceptionally(new IOException("Solver unavailable"));
      assertFalse(session.busy());
      assertTrue(session.notice().details().contains("Solver unavailable"));
      session.runJob(SOLVER, JOB_TARGET);
      session.close();
      channel.reply("ae/job/start", STARTED);
      assertEquals(1, channel.count("ae/job/cancel"));
      assertEquals(0, channel.count("ae/job/result"));
      assertNull(session.job());
    });
  }

  @Test
  void unavailableBaselineRefusesBeginAndScratchWithoutClaimingTheWorker() throws Exception {
    edt(() -> {
      host.text = null;
      session.begin(TOOL, TARGET);
      assertTrue(channel.requests.isEmpty());
      assertFalse(session.busy());
      assertNull(session.tool());
      assertTrue(session.message().contains("Open the design file"));
      session.scratch(TOOL, "ends.ae", "abutment", "new_end", null);
      assertTrue(channel.requests.isEmpty());
      assertFalse(session.busy());
    });
  }

  @Test
  void everyRegisteredListenerReceivesChangesOnTheEdt() throws Exception {
    edt(() -> {
      int[] additional = {0};
      session.onChange(() -> {
        assertTrue(SwingUtilities.isEventDispatchThread());
        additional[0]++;
      });
      begin();
      assertEquals(2, changes);
      assertEquals(2, additional[0]);
    });
  }

  @Test
  void anIdleConnectionChangeDoesNotInventAnEndedToolSession() throws Exception {
    edt(() -> {
      assertEquals("", session.message());
      session.connectionChanged("Engine connection changed. The tool session ended.");
      assertEquals("", session.message());
      assertEquals(0, changes);
      assertNull(session.tool());
      assertFalse(session.busy());
    });
  }

  @Test
  void connectionReplacementClearsLocalStateWithoutCancellingIdsOnTheNewWorker() throws Exception {
    edt(() -> {
      begin();
      session.move("corner", 0, new Point(3500, 5000, 10000));
      session.connectionChanged("Engine connection replaced.");
      assertFalse(session.busy());
      assertNull(session.tool());
      assertNull(session.session());
      assertTrue(session.handles().isEmpty());
      assertTrue(channel.notifications.isEmpty());
      assertEquals(0, channel.count("ae/tool/cancel"));
      assertEquals("Engine connection replaced.", session.message());
      session.begin(TOOL, TARGET);
      session.connectionChanged("Engine connection replaced again.");
      channel.reply("ae/tool/begin", BEGUN);
      assertEquals(0, channel.count("ae/tool/cancel"));
      assertNull(session.session());
    });
  }

  @Test
  void connectionReplacementRejectsCommitResultsAndLateJobStartsWithoutNewWorkerCancels()
      throws Exception {
    edt(() -> {
      begin();
      session.commit();
      session.connectionChanged("Engine restarted.");
      channel.reply("ae/tool/commit", COMMITTED);
      assertTrue(host.applied.isEmpty());
      session.runJob(SOLVER, JOB_TARGET);
      session.connectionChanged("Engine restarted again.");
      channel.reply("ae/job/start", STARTED);
      assertEquals(0, channel.count("ae/job/cancel"));
      assertEquals(0, channel.count("ae/job/result"));
      assertNull(session.job());
      startJob();
      session.connectionChanged("Engine restarted during solve.");
      channel.reply("ae/job/result", RESULT);
      assertNull(session.jobResult());
      assertFalse(session.busy());
      assertEquals(0, channel.count("ae/job/cancel"));
    });
  }

  @Test
  void progressAndStopsFromAReplacementDoNotClaimAnOldJobId() throws Exception {
    edt(() -> {
      startJob();
      channel.generation++;
      channel.emit("ae/job/progress", Map.of("job", JOB, "done", 4L, "total", 10L));
      channel.emit("ae/worker/stopped", stopped("exited", List.of(), List.of(JOB)));
      assertEquals("Job running.", session.message());

      session.cancelJob();
      assertEquals(0, channel.count("ae/job/cancel"));
      assertEquals(ToolSession.CONNECTION_CHANGED, session.message());
      assertFalse(session.jobPending());
      channel.reply("ae/job/result", RESULT);
      assertNull(session.jobResult());

      startJob();
      session.connectionChanged(ToolSession.CONNECTION_CHANGED);
      assertEquals(JOB, session.job());
      channel.reply("ae/job/result", RESULT);
      assertEquals(JobClient.Outcome.DONE, session.jobResult().outcome());
    });
  }

  @Test
  void aQueuedStartReplyCannotHandOffAnIdAfterItsConnectionIsReplaced() throws Exception {
    var handedOff = new AtomicBoolean();
    edt(() -> {
      session.onJobStarted((start, solver) -> handedOff.set(true));
      session.runJob(SOLVER, JOB_TARGET);
      var reply = channel.pending("ae/job/start").reply();
      // Finish reading the old reply while the EDT is still inside this action.
      CompletableFuture.runAsync(() -> reply.complete(STARTED)).join();
      channel.generation++;
    });
    edt(() -> {
      assertFalse(handedOff.get());
      assertFalse(session.jobPending());
      assertEquals(ToolSession.CONNECTION_CHANGED, session.message());
      assertEquals(0, channel.count("ae/job/result"));
      assertEquals(0, channel.count("ae/job/cancel"));
    });
  }

  @Test
  void aResultRequestFailureDoesNotPretendThatTheRemoteJobEnded() throws Exception {
    edt(() -> {
      startJob();
      channel
          .pending("ae/job/result")
          .reply()
          .completeExceptionally(new IOException("Result timed out"));
      assertTrue(session.notice().details().contains("Result timed out"));
      assertEquals("tools.cancel-job", session.notice().actionId());
      assertTrue(session.busy());
      assertEquals(JOB, session.job());
      assertNotNull(session.unavailableReason("begin"));
      assertNull(session.unavailableReason("cancel-job"));
      session.cancelJob();
      channel.reply("ae/job/cancel", null);
      assertFalse(session.busy());
      assertNull(session.job());
    });
  }

  @Test
  void aListenerCanCancelAPendingStartBeforeItSendsARequest() throws Exception {
    edt(() -> {
      session.onChange(() -> {
        if (session.tool() != null && session.session() == null) session.cancel();
      });
      session.begin(TOOL, TARGET);
      assertTrue(channel.requests.isEmpty());
      assertNull(session.tool());
      assertFalse(session.busy());
    });
  }

  @Test
  void gestureStatesPublishOverlayAndOwnedSelectionsWithoutApplyingPreviewEdits() throws Exception {
    edt(() -> {
      beginGestures();
      assertEquals(List.of(), session.picks().getFirst().elements());
      assertTrue(session.ranges().getFirst().value().isEmpty());
      session.pick("targets", List.of("b", "a"));
      assertTrue(session.busy());
      assertEquals(List.of("b", "a"), channel.pending("ae/tool/pick").params().get("elements"));
      var picked = gestureReply("picks", "pick-ordered-success");
      picked.put("handles", Json.object(BEGUN).get("handles"));
      picked.put(
          "overlay",
          Json.object(
                  ToolGestureFixtures.caseNamed("overlays", "pick-overlay-order").get("expected"))
              .get("overlay"));
      channel.reply("ae/tool/pick", picked);
      assertEquals(List.of("b", "a"), session.picks().getFirst().elements());
      assertEquals(2, session.overlay().size());
      var selection = session.picks();
      var numeric = session.ranges();
      session.insert("corner", 0, new Point(2000, 5000, 6000));
      channel.reply(
          "ae/tool/insert", recorded("tool.jsonl", "method", "ae/tool/insert").get("result"));
      assertSame(selection, session.picks());
      assertSame(numeric, session.ranges());
      assertTrue(session.overlay().isEmpty());
      session.range("station", "2/12", "6.250");
      assertEquals("2/12", channel.pending("ae/tool/range").params().get("from"));
      channel.reply("ae/tool/range", gestureReply("ranges", "range-fraction-decimal"));
      assertEquals(
          new ToolClient.RangeValue("1/6", "6.25"),
          session.ranges().getFirst().value().orElseThrow());
      assertTrue(host.applied.isEmpty());
      session.cancel();
      assertTrue(session.overlay().isEmpty());
      assertTrue(session.picks().isEmpty());
      assertTrue(session.ranges().isEmpty());
    });
  }

  @Test
  void worldPicksAcceptOnlyTheInspectedAssemblyAndKeepTheQualifiedName() throws Exception {
    edt(() -> {
      beginGestures();
      session.pick("targets", List.of("bay.a"));
      assertEquals(0, channel.count("ae/tool/pick"));
      host.assembly = "bay";
      for (var invalid : List.of("other.a", "bay.", "bay.other.a", "bay.A")) {
        session.pick("targets", List.of(invalid));
        assertEquals(0, channel.count("ae/tool/pick"), invalid);
      }
      session.pick("targets", List.of("bay.a"));
      assertEquals(List.of("bay.a"), channel.pending("ae/tool/pick").params().get("elements"));
    });
  }

  @Test
  void localGestureRefusalsFollowTheContractAndDoNotSendOrChangeState() throws Exception {
    edt(() -> {
      beginGestures();
      var selections = session.picks();
      var numeric = session.ranges();
      for (String id :
          List.of(
              "unknown-pick",
              "pick-too-few",
              "pick-too-many-before-duplicate",
              "duplicate-before-missing")) {
        var fixture = ToolGestureFixtures.caseNamed("picks", id);
        var request = Json.object(Json.object(fixture.get("input")).get("request"));
        session.pick(
            (String) request.get("pick"),
            Json.array(request.get("elements")).stream().map(String.class::cast).toList());
        var expected = Json.object(Json.object(fixture.get("expected")).get("error"));
        assertNotNull(session.notice(), id);
        assertFalse(session.message().startsWith((String) expected.get("message")), id);
        assertSame(selections, session.picks());
        assertEquals(0, channel.count("ae/tool/pick"));
      }
      for (String id :
          List.of(
              "unknown-range-before-number",
              "range-invalid-from-first",
              "range-zero-denominator",
              "range-negative-zero",
              "range-leading-zero",
              "range-numerator-overflow",
              "range-denominator-overflow",
              "range-reversed")) {
        var fixture = ToolGestureFixtures.caseNamed("ranges", id);
        var request = Json.object(Json.object(fixture.get("input")).get("request"));
        session.range(
            (String) request.get("range"),
            (String) request.get("from"),
            (String) request.get("to"));
        var expected = Json.object(Json.object(fixture.get("expected")).get("error"));
        assertNotNull(session.notice(), id);
        assertFalse(session.message().startsWith((String) expected.get("message")), id);
        if ("Invalid number".equals(expected.get("message")))
          assertTrue(
              session
                  .message()
                  .toLowerCase(Locale.ROOT)
                  .contains((String) Json.object(expected.get("data")).get("endpoint")),
              id);
        assertSame(numeric, session.ranges());
        assertEquals(0, channel.count("ae/tool/range"));
      }
      assertFalse(session.busy());
      assertEquals("1", session.session());
    });
  }

  @Test
  void refusedCallbacksRetainInputsAndTheSessionWhileWorkerFailureEndsIt() throws Exception {
    edt(() -> {
      beginGestures();
      var picks = session.picks();
      var ranges = session.ranges();
      for (String operation : List.of("pick", "range")) {
        if (operation.equals("pick")) session.pick("targets", List.of("a"));
        else session.range("station", "0", "1");
        channel
            .pending("ae/tool/" + operation)
            .reply()
            .completeExceptionally(
                ServeError.of(
                    -32602,
                    "Input refused",
                    Map.of(operation, operation.equals("pick") ? "targets" : "station")));
        assertEquals("1", session.session());
        assertSame(picks, session.picks());
        assertSame(ranges, session.ranges());
        assertFalse(session.busy());
      }
      session.pick("targets", List.of("a"));
      channel.emit("ae/worker/stopped", stopped("tool_failure", List.of("1"), List.of()));
      channel.reply("ae/tool/pick", gestureReply("picks", "pick-ordered-success"));
      assertNull(session.session());
      assertTrue(session.picks().isEmpty());
      assertTrue(session.ranges().isEmpty());
      assertEquals("tool_failure", session.notice().details());
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void aRefusedPickShowsTheToolsReasonAndKeepsThePreviousSelection() throws Exception {
    edt(() -> {
      beginGestures();
      session.pick("targets", List.of("a"));
      replyInputChanged("ae/tool/pick", Map.of());
      var picks = session.picks();
      assertEquals(List.of("a"), picks.getFirst().elements());

      session.pick("targets", List.of("b"));
      channel.refuse("ae/tool/pick", Map.of("pick", "targets", "text", "Road b has no end."));

      assertShows("Road b has no end.");
      assertSame(picks, session.picks());
      assertEquals(List.of("a"), session.picks().getFirst().elements());
    });
  }

  @Test
  void aRefusedRangeShowsTheToolsReasonAndKeepsThePreviousEndpoints() throws Exception {
    edt(() -> {
      beginGestures();
      session.range("station", "2/12", "6.250");
      channel.reply("ae/tool/range", gestureReply("ranges", "range-fraction-decimal"));
      var ranges = session.ranges();

      session.range("station", "0", "900");
      channel.refuse("ae/tool/range", Map.of("range", "station", "text", "The road ends at 40."));

      assertShows("The road ends at 40.");
      assertSame(ranges, session.ranges());
      assertEquals(
          new ToolClient.RangeValue("1/6", "6.25"),
          session.ranges().getFirst().value().orElseThrow());
    });
  }

  @Test
  void aRefusedDrawingShowsTheToolsReasonAndKeepsThePoints() throws Exception {
    edt(() -> {
      var points = beginRefusableDrawing();

      session.commit();
      channel.refuse(
          "ae/tool/gesture", Map.of("gesture", "sequence", "text", "The points cross a river."));

      assertShows("The points cross a river.");
      assertEquals("The points cross a river.", session.drawingError());
      assertEquals(points, session.drawing());
      assertEquals(0, channel.count("ae/tool/commit"));
    });
  }

  @Test
  void aRefusalWithoutAReasonShowsTheGeneralSentence() throws Exception {
    edt(() -> {
      var points = beginRefusableDrawing();

      session.pick("targets", List.of("a"));
      channel.refuse("ae/tool/pick", Map.of("pick", "targets"));
      assertShows(PICK_NOT_TAKEN);

      session.range("station", "0", "1");
      channel.refuse("ae/tool/range", Map.of("range", "station"));
      assertShows(RANGE_NOT_TAKEN);

      session.commit();
      channel.refuse("ae/tool/gesture", Map.of("gesture", "sequence"));
      assertShows(DRAWING_NOT_SAVED);
      assertEquals(points, session.drawing());
    });
  }

  static Stream<Object> reasonsOutsideTheContract() {
    return Stream.of(
        null,
        7L,
        true,
        List.of("Too far."),
        Map.of("text", "Too far."),
        "",
        "   ",
        "a".repeat(201),
        "\ud83d\ude00".repeat(201),
        "Too\nfar.",
        "Too\rfar.",
        "Too\tfar.",
        "Too\u0000far.",
        "Too\u007ffar.",
        "Too\u0085far.",
        "Too\u2028far.",
        "Too\u2029far.",
        "Too \ud83d far.");
  }

  @ParameterizedTest
  @MethodSource("reasonsOutsideTheContract")
  void aReasonOutsideTheContractIsIgnored(Object text) throws Exception {
    edt(() -> {
      var points = beginRefusableDrawing();
      var picks = session.picks();
      var ranges = session.ranges();
      var data = new LinkedHashMap<String, Object>();
      data.put("text", text);

      session.pick("targets", List.of("a"));
      channel.refuse("ae/tool/pick", data);
      assertShows(PICK_NOT_TAKEN);
      assertSame(picks, session.picks());

      session.range("station", "0", "1");
      channel.refuse("ae/tool/range", data);
      assertShows(RANGE_NOT_TAKEN);
      assertSame(ranges, session.ranges());

      session.commit();
      channel.refuse("ae/tool/gesture", data);
      assertShows(DRAWING_NOT_SAVED);
      assertEquals(points, session.drawing());
    });
  }

  @Test
  void aReasonOfTwoHundredCodePointsIsShownWhole() throws Exception {
    edt(() -> {
      beginGestures();
      var reason = "\ud83d\ude00".repeat(200);

      session.range("station", "0", "1");
      channel.refuse("ae/tool/range", Map.of("range", "station", "text", reason));

      assertShows(reason);
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"<html><b>Too far.</b></html>", "<HTML><img src='file:/x'>"})
  void aReasonThatLooksLikeMarkupIsNeverReadAsMarkup(String reason) throws Exception {
    edt(() -> {
      beginRefusableDrawing();

      session.pick("targets", List.of("a"));
      channel.refuse("ae/tool/pick", Map.of("pick", "targets", "text", reason));
      assertShowsLiterally(reason);

      session.range("station", "0", "1");
      channel.refuse("ae/tool/range", Map.of("range", "station", "text", reason));
      assertShowsLiterally(reason);

      session.commit();
      channel.refuse("ae/tool/gesture", Map.of("gesture", "sequence", "text", reason));
      assertShowsLiterally(reason);
      assertFalse(BasicHTML.isHTMLString(session.drawingError()));
    });
  }

  /// The notice the inputs show, over a session that still takes input.
  private void assertShows(String text) {
    assertEquals(text, session.notice().text());
    assertEquals(text, session.message());
    assertEquals("1", session.session());
    assertFalse(session.busy());
  }

  /// The reason reads as written, behind a character that shows nothing and keeps Swing from taking
  /// it as markup.
  private void assertShowsLiterally(String reason) {
    assertShows("\u2060" + reason);
    assertFalse(BasicHTML.isHTMLString(session.notice().text()));
  }

  /// A tool with one pick, one range and a sequence gesture, with two points drawn.
  private List<Point> beginRefusableDrawing() {
    var info =
        new ToolClient.ToolInfo(
            TOOL.component(),
            TOOL.name(),
            TOOL.kinds(),
            TOOL.handles(),
            List.of(new ToolClient.PickSpec("targets", List.of("route"), 1, 2)),
            List.of(new ToolClient.RangeSpec("station")),
            Optional.of(new ToolClient.Sequence(1, 10, false)));
    beginGestures(info, Map.of());
    var points = List.of(new Point(1000, 5000, 1000), new Point(2000, 5000, 1000));
    points.forEach(session::addCell);
    return points;
  }

  @Test
  void gestureBarriersFlushMovesAndRejectOldPreviewsAndLateRepliesAfterConnectionReplacement()
      throws Exception {
    edt(() -> {
      beginGestures();
      session.move("corner", 0, new Point(3500, 5000, 10000));
      session.pick("targets", List.of("a"));
      assertEquals(List.of("ae/tool/begin", "ae/tool/move", "ae/tool/pick"), channel.order);
      var old = preview("1", new Point(2000, 5000, 10000));
      old.put(
          "overlay",
          Json.object(
                  ToolGestureFixtures.caseNamed("overlays", "pick-overlay-order").get("expected"))
              .get("overlay"));
      channel.emit("ae/tool/preview", old);
      assertTrue(session.overlay().isEmpty());
      assertEquals(3500, session.handles().getFirst().position().x());
      var picked = gestureReply("picks", "pick-ordered-success");
      picked.put("handles", Json.object(BEGUN).get("handles"));
      channel.reply("ae/tool/pick", picked);
      session.move("corner", 0, new Point(4500, 5000, 10000));
      session.range("station", "0", "1");
      assertEquals(
          List.of("ae/tool/begin", "ae/tool/move", "ae/tool/pick", "ae/tool/move", "ae/tool/range"),
          channel.order);
      assertNotEquals(
          channel.notifications.getFirst().key(), channel.notifications.getLast().key());
      session.connectionChanged("Engine replaced.");
      channel.reply("ae/tool/range", gestureReply("ranges", "range-fraction-decimal"));
      assertNull(session.session());
      assertTrue(session.picks().isEmpty());
      assertTrue(session.ranges().isEmpty());
      assertTrue(session.overlay().isEmpty());
      assertEquals(0, channel.count("ae/tool/cancel"));
    });
  }

  @Test
  void staleMovePreviewsNeverReplaceTheOverlayForNewerLocalIntent() throws Exception {
    edt(() -> {
      begin();
      var marks =
          Json.object(
                  ToolGestureFixtures.caseNamed("overlays", "pick-overlay-order").get("expected"))
              .get("overlay");
      var old = preview("1", new Point(3000, 5000, 10000));
      old.put("overlay", marks);
      session.move("corner", 0, new Point(4500, 5000, 10000));
      channel.emit("ae/tool/preview", old);
      assertTrue(session.overlay().isEmpty());
      session.insert("corner", 1, new Point(2000, 5000, 6000));
      channel.reply(
          "ae/tool/insert", recorded("tool.jsonl", "method", "ae/tool/insert").get("result"));
      var current = preview("1", new Point(2000, 5000, 10000));
      current.put("overlay", marks);
      channel.emit("ae/tool/preview", current);
      assertEquals(2, session.overlay().size());
      assertTrue(host.applied.isEmpty());
    });
  }

  @Test
  void handlesOnlyScratchSendsTheRequestAndWorkerRefusalLeavesNoSession() throws Exception {
    edt(() -> {
      var expected =
          Json.object(
              ToolGestureFixtures.caseNamed("handles", "handles-scratch-refused").get("expected"));
      session.scratch(TOOL, "ends.ae", "abutment", "new_end", null);
      assertTrue(session.busy());
      assertSame(TOOL, session.tool());
      assertEquals(
          Map.of(
              "component", TOOL.component(),
              "tool", TOOL.name(),
              "path", "ends.ae",
              "kind", "abutment",
              "name", "new_end"),
          channel.pending("ae/tool/scratch").params());
      channel
          .pending("ae/tool/scratch")
          .reply()
          .completeExceptionally(ServeError.of(-32602, (String) expected.get("error"), Map.of()));
      assertEquals("go.element", session.notice().actionId());
      assertTrue(session.notice().details().contains((String) expected.get("error")));
      assertFalse(session.notice().text().contains((String) expected.get("error")));
      assertEquals(expected.get("session"), session.session() != null);
      assertNull(session.tool());
      assertFalse(session.busy());
      assertTrue(session.handles().isEmpty());
      assertTrue(session.overlay().isEmpty());
      assertTrue(session.picks().isEmpty());
      assertTrue(session.ranges().isEmpty());
      assertNull(session.unavailableReason("begin"));
      assertEquals(0, channel.count("ae/tool/cancel"));
      assertTrue(host.applied.isEmpty());
      assertEquals("original", host.text);
    });
  }

  @Test
  void handlesOnlyBeginRefusalsRemainVisibleAndLeaveNoSession() throws Exception {
    edt(() -> {
      for (String id : List.of("absent-box-refused", "coordinate-conversion-overflow")) {
        var expected = Json.object(ToolGestureFixtures.caseNamed("handles", id).get("expected"));
        session.begin(TOOL, TARGET);
        assertTrue(session.busy(), id);
        channel
            .pending("ae/tool/begin")
            .reply()
            .completeExceptionally(ServeError.of(-32602, (String) expected.get("error"), Map.of()));
        assertTrue(session.canRetry(), id);
        assertTrue(session.notice().details().contains((String) expected.get("error")), id);
        assertEquals(expected.get("session"), session.session() != null, id);
        assertNull(session.tool(), id);
        assertFalse(session.busy(), id);
        assertTrue(session.handles().isEmpty(), id);
        assertTrue(session.overlay().isEmpty(), id);
        assertTrue(session.picks().isEmpty(), id);
        assertTrue(session.ranges().isEmpty(), id);
        assertNull(session.unavailableReason("begin"), id);
      }
      assertEquals(0, channel.count("ae/tool/cancel"));
      assertTrue(host.applied.isEmpty());
      session.begin(TOOL, TARGET);
      channel.reply("ae/tool/begin", BEGUN);
      session.pick("targets", List.of("a"));
      assertTrue(session.notice().text().contains("targets"));
      session.range("station", "0", "1");
      assertTrue(session.notice().text().contains("station"));
    });
  }

  private void beginGestures() {
    beginGestures(Map.of());
  }

  /// Begins a tool with one pick and one range, with `extra` among what the engine answers.
  private void beginGestures(Map<String, Object> extra) {
    var info =
        new ToolClient.ToolInfo(
            TOOL.component(),
            TOOL.name(),
            TOOL.kinds(),
            TOOL.handles(),
            List.of(new ToolClient.PickSpec("targets", List.of("route"), 1, 2)),
            List.of(new ToolClient.RangeSpec("station")));
    beginGestures(info, extra);
  }

  private void beginGestures(ToolClient.ToolInfo info, Map<String, Object> extra) {
    session.begin(info, TARGET);
    var begun = new LinkedHashMap<>(Json.object(BEGUN));
    begun.put(
        "picks",
        List.of(
            Map.of(
                "name",
                "targets",
                "kinds",
                List.of("route"),
                "min",
                1L,
                "max",
                2L,
                "elements",
                List.of())));
    var range = new LinkedHashMap<String, Object>();
    range.put("name", "station");
    range.put("value", null);
    begun.put("ranges", List.of(range));
    begun.putAll(extra);
    channel.reply("ae/tool/begin", begun);
  }

  /// Answers an `ae/tool/insert` or `ae/tool/remove`.
  private void replyHandled(String method, Map<String, Object> extra) {
    var state =
        new LinkedHashMap<>(
            Json.object(recorded("tool.jsonl", "method", "ae/tool/insert").get("result")));
    state.putAll(extra);
    channel.reply(method, state);
  }

  /// Answers an `ae/tool/pick` or `ae/tool/range`, which says what the picks and ranges are now.
  private void replyInputChanged(String method, Map<String, Object> extra) {
    var range = new LinkedHashMap<String, Object>();
    range.put("name", "station");
    range.put("value", null);
    var targets =
        Map.of(
            "name",
            "targets",
            "kinds",
            List.of("route"),
            "min",
            1L,
            "max",
            2L,
            "elements",
            List.of("a"));
    var state = new LinkedHashMap<String, Object>(extra);
    state.put("handles", Json.object(BEGUN).get("handles"));
    state.put("overlay", List.of());
    state.put("picks", List.of(targets));
    state.put("ranges", List.of(range));
    channel.reply(method, state);
  }

  private static Map<String, Object> gestureReply(String file, String id) {
    var state =
        new LinkedHashMap<>(Json.object(ToolGestureFixtures.caseNamed(file, id).get("expected")));
    state.remove("callback");
    return state;
  }

  private void begin() {
    session.begin(TOOL, TARGET);
    channel.reply("ae/tool/begin", BEGUN);
  }

  private void handoffDrawing(Point point) {
    var drawing =
        new ToolClient.ToolInfo(
            TOOL.component(),
            TOOL.name(),
            TOOL.kinds(),
            TOOL.handles(),
            List.of(),
            List.of(),
            Optional.of(new ToolClient.Sequence(1, 10, false)));
    session.begin(drawing, TARGET);
    channel.reply("ae/tool/begin", BEGUN);
    session.addCell(point);
    host.hold = true;
    session.commit();
    channel.reply("ae/tool/gesture", preview(session.session(), point));
    channel.reply("ae/tool/commit", COMMITTED);
  }

  private void startJob() {
    session.runJob(SOLVER, JOB_TARGET);
    channel.reply("ae/job/start", STARTED);
  }

  private static Map<String, Object> preview(String id, Point point) {
    var preview =
        new LinkedHashMap<>(
            Json.object(recorded("tool.jsonl", "notification", "ae/tool/preview").get("params")));
    var points = new ArrayList<>(Json.array(preview.get("handles")));
    var first = new LinkedHashMap<>(Json.object(points.getFirst()));
    first.put("position", point.toJson());
    points.set(0, first);
    preview.put("handles", points);
    preview.put("session", id);
    return preview;
  }

  private static Map<String, Object> stopped(
      String reason, List<String> sessions, List<String> jobs) {
    return Map.of("reason", reason, "sessions", sessions, "jobs", jobs);
  }

  private static Object cancelledResult() {
    var result = new LinkedHashMap<>(Json.object(RESULT));
    result.put("outcome", "cancelled");
    result.put("edit", null);
    result.put("files", List.of());
    return result;
  }

  private static Path root() {
    return Path.of(System.getProperty("studio.root", "."));
  }

  private static Map<String, Object> recorded(String file, String kind, String method) {
    try (var lines = Files.lines(root().resolve("demo/serve").resolve(file))) {
      return lines
          .map(line -> Json.object(Json.parse(line)))
          .filter(recording -> method.equals(recording.get(kind)))
          .findFirst()
          .orElseThrow();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static void edt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private static final class Host implements ToolSession.Host {
    String text = "original";
    String assembly;
    boolean editsDesign = true;
    boolean hold;
    Consumer<String> completion;
    final List<WorkspaceEdit> applied = new ArrayList<>();

    @Override
    public String assembly() {
      return assembly;
    }

    @Override
    public String text(String path) {
      assertTrue(SwingUtilities.isEventDispatchThread());
      assertEquals("ends.ae", path);
      return text;
    }

    @Override
    public boolean editsDesign() {
      return editsDesign;
    }

    @Override
    public void apply(WorkspaceEdit edit, Consumer<String> done) {
      assertTrue(SwingUtilities.isEventDispatchThread());
      applied.add(edit);
      completion = done;
      if (!hold) done.accept(null);
    }
  }

  /// Contract replies are recorded Engine replies; scheduling and refusals remain test-controlled.
  private static final class Channel implements ServeChannel {
    record Request(String method, Map<String, Object> params, CompletableFuture<Object> reply) {}

    record Notification(String method, Map<String, Object> params, Object key) {}

    final List<Request> requests = new ArrayList<>();
    final List<Notification> notifications = new ArrayList<>();
    final List<String> order = new ArrayList<>();
    final Map<String, List<Consumer<Map<String, Object>>>> listeners = new HashMap<>();
    volatile long generation;
    boolean ready = true;
    CountDownLatch notified;

    @Override
    public long generation() {
      return generation;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      assertTrue(SwingUtilities.isEventDispatchThread());
      if (method.equals("ae/workspace/members"))
        return CompletableFuture.completedFuture(
            recorded("workspace.jsonl", "method", method).get("result"));
      var reply = new CompletableFuture<Object>();
      requests.add(new Request(method, params, reply));
      order.add(method);
      return reply;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      assertTrue(SwingUtilities.isEventDispatchThread());
      if (!ready) return false;
      notifications.add(new Notification(method, params, key));
      order.add(method);
      if (notified != null) notified.countDown();
      return true;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      listeners.computeIfAbsent(method, ignored -> new ArrayList<>()).add(listener);
      return () -> listeners.get(method).remove(listener);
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

    /// Refuses the pending input as the tool does, with `data` as the error's.
    void refuse(String method, Map<String, Object> data) {
      pending(method).reply().completeExceptionally(ServeError.of(-32602, "Input refused", data));
    }

    long count(String method) {
      return requests.stream().filter(request -> request.method().equals(method)).count();
    }

    void emit(String method, Map<String, Object> params) {
      List.copyOf(listeners.getOrDefault(method, List.of()))
          .forEach(listener -> listener.accept(params));
    }

    int listenerCount() {
      return listeners.values().stream().mapToInt(List::size).sum();
    }
  }
}
