package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Viewport;
import org.junit.jupiter.api.Test;

class FakeSurveyTest {
  private static final Jobs.Box BOX = new Jobs.Box(new Jobs.Cell(1, 2, 3), new Jobs.Cell(4, 5, 6));

  private static Jobs.SurveyRequest request(Jobs.SurveyArea area) {
    return new Jobs.SurveyRequest("copy_style", area, Map.of("name", "stone"), "surveyed.ae");
  }

  @Test
  void aModuleHearsOfItsProposalReadsItAndSuppliesAPreview() {
    var context = Edt.call(FakeStudioContext::new);
    var states = new ArrayList<String>();
    var decisions = new ArrayList<String>();
    var read = new AtomicReference<byte[]>();
    var job =
        Edt.call(() -> {
          context.selectionBounds(BOX);
          var started = context.jobs().startSurvey(request(Jobs.SurveyArea.SELECTION));
          started.follow(update -> {
            states.add(update.state());
            var data = started.proposedData().orElseThrow();
            data.onDecision(decisions::add);
            data.preparePreview(() -> {
              var file = data.files().getFirst();
              read.set(data.read(file, 100));
              var none = new Viewport.Overlay(List.of(), List.of(), "Survey");
              return new Jobs.Preview(none, none, "Adds " + file, side -> {});
            });
          });
          return started;
        });
    var survey = Edt.call(() -> context.startedSurveys().getFirst());

    Edt.call(() -> {
      assertEquals(request(Jobs.SurveyArea.SELECTION), survey.request());
      assertEquals(Optional.of(BOX), survey.box());
      assertEquals(Optional.of(BOX), job.surveyedBox());
      assertEquals("running", job.current().state());
      var proposed = new byte[] {1, 2, 3};
      survey.propose(Map.of("data/kits/stone.aekit", proposed), Optional.empty());
      proposed[0] = 9;
      assertEquals(Optional.empty(), survey.preview());
      return null;
    });
    context.runBackgroundTasks();

    Edt.call(() -> {
      assertEquals(List.of("done"), states);
      assertArrayEquals(new byte[] {1, 2, 3}, read.get());
      assertEquals("Adds data/kits/stone.aekit", survey.preview().orElseThrow().summary());
      var data = job.proposedData().orElseThrow();
      assertTrue(data.pending());
      // As Studio refuses it: the bytes are read away from the event thread.
      assertThrows(IllegalStateException.class, data::files);
      survey.decide("accepted");
      assertFalse(data.pending());
      assertEquals(Optional.empty(), job.proposedData());
      assertThrows(IllegalStateException.class, () -> survey.decide("rejected"));
      return null;
    });
    assertEquals(List.of("accepted"), decisions);
    Edt.call(() -> {
      job.close();
      assertEquals(List.of(), context.outstandingRegistrations());
      context.close();
      return null;
    });
  }

  @Test
  void aProposalIsReadLikeStudios() throws Exception {
    var context = Edt.call(FakeStudioContext::new);
    var data =
        Edt.call(() -> {
          context.selectionBounds(BOX);
          var job = context.jobs().startSurvey(request(Jobs.SurveyArea.SELECTION));
          context
              .startedSurveys()
              .getFirst()
              .propose(Map.of("data/a.txt", new byte[8]), Optional.empty());
          return job.proposedData().orElseThrow();
        });

    assertEquals(List.of("data/a.txt"), data.files());
    assertThrows(IOException.class, () -> data.read(100));
    assertThrows(IOException.class, () -> data.read("data/a.txt", 7));
    assertThrows(IllegalArgumentException.class, () -> data.read("data/b.txt", 100));
    assertThrows(IllegalArgumentException.class, () -> data.read("data/a.txt", -1));
    Edt.call(() -> {
      context.startedSurveys().getFirst().decide("discarded");
      return null;
    });
    assertThrows(IllegalStateException.class, () -> data.read("data/a.txt", 100));
    Edt.call(() -> {
      context.close();
      return null;
    });
  }

  @Test
  void aDrawnSurveyWaitsForTheTestToDrawItsBox() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var job = context.jobs().startSurvey(request(Jobs.SurveyArea.DRAWN_BOX));
      var survey = context.startedSurveys().getFirst();
      var states = new ArrayList<String>();
      job.follow(update -> states.add(update.state()));
      assertEquals("pending", job.current().state());
      assertEquals(Optional.empty(), job.surveyedBox());
      assertThrows(IllegalStateException.class, () -> survey.propose(Map.of(), Optional.empty()));

      survey.draw(BOX);
      assertEquals(Optional.of(BOX), job.surveyedBox());
      assertThrows(IllegalStateException.class, () -> survey.draw(BOX));
      var report = Optional.of(new Jobs.Report("Nothing there to copy.", List.of()));
      survey.end("failed", "The engine refused the proposal.", report);

      assertEquals(List.of("running", "failed"), states);
      assertEquals("The engine refused the proposal.", job.current().message());
      assertEquals(report, job.current().report());
      assertThrows(
          IllegalStateException.class, () -> survey.end("stopped", "Again.", Optional.empty()));
      // As in Studio, an ended survey is not told that it was cancelled.
      job.cancel();
      assertEquals(List.of("running", "failed"), states);
      context.close();
      return null;
    });
  }

  @Test
  void aSurveyIsRefusedWhereStudioRefusesIt() {
    var context = Edt.call(FakeStudioContext::new);
    var jobs = Edt.call(context::jobs);
    assertThrows(
        IllegalStateException.class, () -> jobs.startSurvey(request(Jobs.SurveyArea.DRAWN_BOX)));
    Edt.call(() -> {
      var unselected =
          assertThrows(
              IllegalStateException.class,
              () -> jobs.startSurvey(request(Jobs.SurveyArea.SELECTION)));
      assertEquals(
          "Select what the survey should cover, then run it again.", unselected.getMessage());

      var solve = jobs.start(new Jobs.Request("grade", Map.of("element", "road")));
      var behindSolve =
          assertThrows(
              IllegalStateException.class,
              () -> jobs.startSurvey(request(Jobs.SurveyArea.DRAWN_BOX)));
      assertEquals("This extension already has a solve in progress.", behindSolve.getMessage());
      solve.cancel();

      var survey = jobs.startSurvey(request(Jobs.SurveyArea.DRAWN_BOX));
      for (var second :
          List.<Runnable>of(
              () -> jobs.startSurvey(request(Jobs.SurveyArea.DRAWN_BOX)),
              () -> jobs.start(new Jobs.Request("grade", Map.of("element", "road"))))) {
        var refused = assertThrows(IllegalStateException.class, second::run);
        assertEquals("This extension already has a survey in progress.", refused.getMessage());
      }
      survey.cancel();
      jobs.startSurvey(request(Jobs.SurveyArea.DRAWN_BOX)).close();
      assertEquals(2, context.startedSurveys().size());
      var unstarted = context.startedSurveys().getLast();
      assertEquals("cancelled", unstarted.current().state());
      context.close();
      return null;
    });
  }

  // Plants: a cancel that takes a proposal away, or one that frees the site's job while the survey
  // is still stopping.
  @Test
  void cancelAndCloseDoAsStudios() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      context.selectionBounds(BOX);
      var jobs = context.jobs();
      var cancelled = jobs.startSurvey(request(Jobs.SurveyArea.SELECTION));
      var states = new ArrayList<String>();
      cancelled.follow(update -> states.add(update.state()));
      cancelled.cancel();
      cancelled.cancel();
      assertEquals(List.of("cancelling"), states);
      assertThrows(
          IllegalStateException.class, () -> jobs.startSurvey(request(Jobs.SurveyArea.SELECTION)));
      context.startedSurveys().getFirst().end("cancelled", "Survey stopped.", Optional.empty());
      assertEquals(List.of("cancelling", "cancelled"), states);

      var closed = jobs.startSurvey(request(Jobs.SurveyArea.SELECTION));
      var unheard = new ArrayList<String>();
      closed.follow(update -> unheard.add(update.state()));
      closed.close();
      // As in Studio, which publishes nothing on closing.
      assertEquals("running", closed.current().state());
      assertThrows(
          IllegalStateException.class,
          () -> jobs.start(new Jobs.Request("grade", Map.of("element", "road"))));
      context.startedSurveys().get(1).end("stopped", "Survey stopped.", Optional.empty());
      assertEquals(List.of(), unheard);

      var proposing = jobs.startSurvey(request(Jobs.SurveyArea.SELECTION));
      var report = Optional.of(new Jobs.Report("Copied a style.", List.of()));
      context.startedSurveys().get(2).propose(Map.of("data/a.txt", new byte[1]), report);
      proposing.cancel();
      assertEquals("done", proposing.current().state());
      assertEquals(report, proposing.current().report());
      assertTrue(proposing.proposedData().orElseThrow().pending());
      context.startedSurveys().get(2).decide("accepted");
      context.close();
      return null;
    });
  }

  // Plants: a preview taken after Review opened or twice, and a closed handle that keeps its
  // proposal or its listeners.
  @Test
  void aProposalTakesOnePreviewWhileItIsOffered() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      context.selectionBounds(BOX);
      var jobs = context.jobs();
      var none = new Viewport.Overlay(List.of(), List.of(), "Survey");
      var supplied = new Jobs.Preview(none, none, "Adds nothing", side -> {});

      var first = jobs.startSurvey(request(Jobs.SurveyArea.SELECTION));
      var survey = context.startedSurveys().getFirst();
      assertThrows(IllegalStateException.class, survey::openReview);
      survey.propose(Map.of(), Optional.empty());
      var data = first.proposedData().orElseThrow();
      data.preparePreview(() -> supplied);
      assertThrows(IllegalStateException.class, () -> data.preparePreview(() -> supplied));

      var second = jobs.startSurvey(request(Jobs.SurveyArea.SELECTION));
      context.startedSurveys().get(1).propose(Map.of(), Optional.empty());
      var late = second.proposedData().orElseThrow();
      late.onDecision(decision -> {});
      context.startedSurveys().get(1).openReview();
      var refused =
          assertThrows(IllegalStateException.class, () -> late.preparePreview(() -> supplied));
      assertEquals("Supply one preview while the job result is offered.", refused.getMessage());

      second.close();
      assertFalse(late.pending());
      assertEquals(Optional.empty(), second.proposedData());
      first.close();
      var held = context.outstandingRegistrations();
      assertTrue(held.stream().noneMatch(name -> name.startsWith("job ")), held.toString());
      context.close();
      return null;
    });
  }
}
