package org.assemblyengine.studio.testkit;

import static org.assemblyengine.studio.testkit.DrawnContributions.at;
import static org.assemblyengine.studio.testkit.DrawnContributions.line;
import static org.assemblyengine.studio.testkit.DrawnContributions.marker;
import static org.assemblyengine.studio.testkit.DrawnContributions.overlay;
import static org.assemblyengine.studio.testkit.DrawnContributions.run;
import static org.assemblyengine.studio.testkit.DrawnContributions.selected;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Viewport;
import org.junit.jupiter.api.Test;

class FakeDrawingTest {
  private static void onEdt(Consumer<FakeStudioContext> test) {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      test.accept(context);
      context.close();
      return null;
    });
  }

  @Test
  void overlaysAreReadWhenAskedInRegistrationOrder() {
    onEdt(context -> {
      var reads = new AtomicInteger();
      var handle =
          context.overlay(
              "limit",
              () -> {
                reads.incrementAndGet();
                return new Viewport.Overlay(List.of(), List.of(), "Read " + reads.get());
              });
      context.overlay("guide", () -> overlay());
      assertEquals(List.of("limit", "guide"), context.overlayIds());
      assertEquals(0, reads.get());
      assertEquals("Read 1", context.readOverlay("limit").caption());
      assertEquals("Read 2", context.readOverlay("limit").caption());
      handle.close();
      assertEquals(List.of("guide"), context.overlayIds());
      var gone = assertThrows(IllegalArgumentException.class, () -> context.readOverlay("limit"));
      assertEquals("No contributed overlay: limit", gone.getMessage());
    });
  }

  @Test
  void aSupplierThatGivesNothingIsRefused() {
    onEdt(context -> {
      context.overlay("empty", () -> null);
      var error = assertThrows(NullPointerException.class, () -> context.readOverlay("empty"));
      assertEquals("Overlay snapshot is null.", error.getMessage());
    });
  }

  @Test
  void aRegistrationWithoutASupplierIsRefused() {
    onEdt(context -> {
      assertThrows(NullPointerException.class, () -> context.overlay("none", null));
      assertEquals(List.of(), context.overlayIds());
      assertEquals(List.of(), context.outstandingRegistrations());
    });
  }

  @Test
  void whatWasReadStaysAsReadWhenTheSourceChangesItsLists() {
    onEdt(context -> {
      var source = line("Deck");
      var lines = new java.util.ArrayList<>(source.lines);
      var bands = new java.util.ArrayList<ProfileSource.Band>();
      var markers = new java.util.ArrayList<>(List.of(marker("p1", 2)));
      source.lines = lines;
      source.bands = bands;
      source.markers = markers;
      context.profile("section", source);
      var read = context.readProfile("section");
      lines.clear();
      markers.clear();
      assertEquals(1, read.lines().size());
      assertEquals(1, read.markers().size());
      assertEquals(read, context.readProfile("section"));
    });
  }

  @Test
  void aMarkerPastTheLastRunLengthensTheSection() {
    onEdt(context -> {
      var source = line("Deck");
      source.markers = List.of(marker("far", 14));
      context.profile("section", source);
      context.pickProfileDistance(14);
      assertEquals(14, source.picks.getLast().distance());
      assertThrows(IllegalArgumentException.class, () -> context.pickProfileDistance(14.5));
    });
  }

  private static Viewport.Line stroke(String color, String size) {
    return new Viewport.Line(at(0, 0, 0), at(1, 0, 0), color, size);
  }

  private static void refused(Viewport.Primitive primitive, String message) {
    onEdt(context -> {
      context.overlay("bad", () -> overlay(primitive));
      var error = assertThrows(RuntimeException.class, () -> context.readOverlay("bad"));
      assertTrue(error.getMessage().contains(message), error.getMessage());
    });
  }

  @Test
  void unknownTokensAreRefusedAsStudioRefusesThem() {
    refused(stroke("nope", "stroke-selection"), "no color token nope");
    refused(stroke("cad-selection", "nope"), "no size token nope");
    refused(stroke("cad-selection", "radius-none"), "Line stroke must be positive.");
    refused(new Viewport.Label(at(0, 0, 0), "A", "nope", "ui-caption"), "no color token nope");
    refused(
        new Viewport.Label(at(0, 0, 0), "A", "cad-selection", "stroke-selection"),
        "no type token stroke-selection");
    refused(new Viewport.ShadedColumn(at(0, 0, 0), at(1, 1, 1), "nope"), "no color token");
    refused(
        new Viewport.Shape(List.of(at(0, 0, 0), at(1, 0, 0), at(0, 0, 1)), "nope"),
        "no color token");
    refused(
        new Viewport.Outline(
            at(0, 0, 0), at(1, 1, 1), "cad-selection", "nope", Viewport.LineStyle.SOLID),
        "no size token nope");
    refused(
        new Viewport.Pickable(List.of(stroke("nope", "stroke-selection")), "Item", () -> {}),
        "no color token nope");
  }

  @Test
  void geometryStudioCannotDrawIsRefused() {
    refused(
        new Viewport.Line(at(0, Double.NaN, 0), at(1, 0, 0), "cad-selection", "stroke-selection"),
        "Overlay coordinates must be finite.");
    refused(
        new Viewport.Line(at(0, 0, 0), null, "cad-selection", "stroke-selection"),
        "Overlay point is null.");
    refused(
        new Viewport.Label(at(Double.POSITIVE_INFINITY, 0, 0), "A", "cad-selection", "ui-caption"),
        "finite");
    refused(
        new Viewport.Shape(List.of(at(0, 0, 0), at(1, 0, 0)), "earth-cut"),
        "A shape needs three vertices.");
    refused(
        new Viewport.Shape(List.of(at(0, 0, 0), at(0, 0, 0), at(0, 0, 0)), "earth-cut"),
        "Shape extent must be finite and nonzero.");
    refused(
        new Viewport.Shape(List.of(at(0, 0, 0), at(1, 0, 0), at(2, 0, 0)), "earth-cut"),
        "Shape vertices are collinear.");
    refused(
        new Viewport.Shape(
            List.of(at(0, 0, 0), at(4, 0, 0), at(4, 0, 4), at(0, 1, 4)), "earth-cut"),
        "Shape vertices must be planar.");
    refused(
        new Viewport.ShadedColumn(at(2, 0, 0), at(1, 1, 1), "earth-fill"),
        "Box minimum must not exceed its maximum.");
    refused(
        new Viewport.Outline(
            at(0, 2, 0),
            at(1, 1, 1),
            "cad-selection",
            "stroke-selection",
            Viewport.LineStyle.SOLID),
        "Box minimum must not exceed its maximum.");
  }

  @Test
  void aPlanarShapeAndAFlatBoxAreTaken() {
    onEdt(context -> {
      context.overlay(
          "shapes",
          () ->
              overlay(
                  // The first three corners are in a line.
                  new Viewport.Shape(
                      List.of(at(0, 1, 0), at(2, 3, 0), at(4, 5, 0), at(4, 5, 4), at(0, 1, 4)),
                      "earth-cut"),
                  new Viewport.ShadedColumn(at(0, 0, 0), at(0, 0, 0), "earth-fill")));
      assertEquals(2, context.readOverlay("shapes").primitives().size());
    });
  }

  @Test
  void aSourceIsReadWhenMountedAndAgainOnlyAfterItSignals() {
    var context = new FakeStudioContext();
    var source = line("Deck");
    source.sideOn = true;
    Edt.call(() -> {
      context.profile("section", source);
      assertEquals(List.of("listen"), source.reads);
      return null;
    });
    Edt.call(() -> {
      assertEquals(
          List.of("listen", "sideOn", "lines", "bands", "markers", "element", "selectedAt"),
          source.reads);
      source.lines = List.of(run("Soffit", 0, 4));
      assertEquals("Deck", context.readProfile("section").lines().getFirst().label());
      source.signal();
      source.signal();
      source.reads.clear();
      assertEquals("Soffit", context.readProfile("section").lines().getFirst().label());
      context.readProfile("section");
      assertEquals(1, source.reads.stream().filter("lines"::equals).count());
      assertTrue(context.readProfile("section").sideOn());
      context.close();
      return null;
    });
  }

  @Test
  void aSignalFromAnotherThreadIsReadOnTheNextAsk() {
    var context = new FakeStudioContext();
    var source = line("Deck");
    Edt.call(() -> context.profile("section", source));
    Edt.call(() -> source.lines = List.of(run("Soffit", 0, 4)));
    source.signal();
    Edt.call(() -> {
      assertEquals("Soffit", context.readProfile("section").lines().getFirst().label());
      context.close();
      return null;
    });
  }

  @Test
  void aFailedReadGoesToWhoeverAsksAndClearsWithTheNextSignal() {
    onEdt(context -> {
      var source = line("Deck");
      source.failure = new IllegalStateException("not loaded");
      context.profile("section", source);
      context.select(selected("bridge"));
      assertSame(
          source.failure,
          assertThrows(IllegalStateException.class, () -> context.readProfile("section")));
      assertSame(
          source.failure, assertThrows(IllegalStateException.class, context::shownProfileIds));
      source.failure = null;
      source.signal();
      assertEquals(List.of("section"), context.shownProfileIds());
    });
  }

  private static void unreadable(DrawnContributions.Source source, String message) {
    onEdt(context -> {
      context.profile("section", source);
      var error =
          assertThrows(IllegalArgumentException.class, () -> context.readProfile("section"));
      assertEquals(message, error.getMessage());
    });
  }

  @Test
  void whatStudioLeavesOffTheChartIsRefused() {
    var lines = line("Deck");
    var points = lines.lines.getFirst().points();
    lines.lines = List.of(new ProfileSource.Line("Deck", points, "nope"));
    unreadable(lines, "no color token nope");
    var bands = new DrawnContributions.Source();
    bands.bands = List.of(new ProfileSource.Band("Ground", points, points, "nope"));
    unreadable(bands, "no color token nope");
    var markers = new DrawnContributions.Source();
    markers.markers = List.of(marker("p1", 1), marker("p1", 2));
    unreadable(markers, "Two profile markers have the id p1.");
    var behind = line("Deck");
    behind.selectedAt = OptionalDouble.of(-1);
    unreadable(behind, "The selected distance of a profile must be finite and not negative.");
    var nowhere = line("Deck");
    nowhere.selectedAt = OptionalDouble.of(Double.NaN);
    unreadable(nowhere, "The selected distance of a profile must be finite and not negative.");
    var endless = line("Deck");
    endless.selectedAt = OptionalDouble.of(Double.POSITIVE_INFINITY);
    unreadable(endless, "The selected distance of a profile must be finite and not negative.");
  }

  @Test
  void theChartFollowsTheSelectionToTheLastElementASourceNames() {
    onEdt(context -> {
      var bridge = line("Deck");
      bridge.element = "bridge";
      var tunnel = line("Bore");
      tunnel.element = "tunnel";
      context.profile("bridge", bridge);
      context.profile("tunnel", tunnel);
      context.profile("ground", line("Ground"));
      context.profile("blank", new DrawnContributions.Source());
      assertEquals(List.of("ground"), context.shownProfileIds());
      context.select(selected("tunnel"));
      assertEquals(List.of("tunnel", "ground"), context.shownProfileIds());
      context.select(selected());
      assertEquals(List.of("tunnel", "ground"), context.shownProfileIds());
      context.select(selected("shed"));
      assertEquals(List.of("tunnel", "ground"), context.shownProfileIds());
      context.select(selected("tunnel", "bridge", "shed"));
      assertEquals(List.of("bridge", "ground"), context.shownProfileIds());
      assertEquals(List.of("bridge", "tunnel", "ground", "blank"), context.profileIds());
      assertEquals("Bore", context.readProfile("tunnel").lines().getFirst().label());
    });
  }

  @Test
  void theChartKeepsAnElementChosenBetweenTwoAsks() {
    onEdt(context -> {
      var bridge = line("Deck");
      bridge.element = "bridge";
      context.profile("bridge", bridge);
      context.select(selected("bridge"));
      context.select(selected("shed"));
      assertEquals(List.of("bridge"), context.shownProfileIds());
    });
  }

  @Test
  void aSourceThatNamesTheElementLaterIsFollowedThen() {
    onEdt(context -> {
      var source = line("Deck");
      source.element = "other";
      context.profile("section", source);
      context.select(selected("bridge"));
      assertEquals(List.of(), context.shownProfileIds());
      source.element = "bridge";
      source.signal();
      assertEquals(List.of("section"), context.shownProfileIds());
    });
  }

  @Test
  void freshDrawingRequestsKeepTheirFieldAndElementOrderAfterTheCallerChangesBoth() {
    onEdt(context -> {
      var tool =
          context.tool(
              new Viewport.Tool(
                  "draw",
                  "Draw",
                  "Draw a shape.",
                  "area",
                  "worker",
                  "start",
                  java.util.Optional::empty,
                  true));
      var first = new ArrayList<>(List.of("b", "a"));
      var picks = new LinkedHashMap<String, List<String>>();
      picks.put("start", first);
      picks.put("middle", List.of("d", "c"));
      picks.put("end", List.of("f", "e"));
      tool.requestActivation(picks);
      first.clear();
      picks.clear();
      var requests = context.toolActivations();
      tool.requestActivation();
      tool.requestActivation(Map.of());
      tool.close();
      assertThrows(IllegalStateException.class, () -> tool.requestActivation(Map.of()));
      assertEquals(1, requests.size());
      assertEquals("draw", requests.getFirst().id());
      var recorded = requests.getFirst().picks();
      assertEquals(List.of("start", "middle", "end"), List.copyOf(recorded.keySet()));
      assertEquals(List.of("b", "a"), recorded.get("start"));
      assertEquals(List.of("d", "c"), recorded.get("middle"));
      assertEquals(List.of("f", "e"), recorded.get("end"));
      assertThrows(UnsupportedOperationException.class, recorded::clear);
      assertThrows(UnsupportedOperationException.class, recorded.get("start")::clear);
      assertEquals(
          List.of(requests.getFirst(), new FakeStudioContext.ToolActivation("draw", Map.of())),
          context.toolActivations());
    });
  }

  @Test
  void aFinishedDrawingMovesTheChartToWhatItSelected() {
    onEdt(context -> {
      context.tool(
          new Viewport.Tool(
              "span",
              "Span",
              "Span a gap",
              "inspect",
              "span",
              "span",
              java.util.Optional::empty,
              true));
      var source = line("Deck");
      source.element = "bridge";
      context.profile("section", source);
      context.finishTool(
          "span",
          new Viewport.Finished(
              List.of(), selected(), selected("bridge"), java.util.Optional.empty()));
      context.select(selected("shed"));
      assertEquals(List.of("section"), context.shownProfileIds());
    });
  }

  @Test
  void overlaysAndProfilesShareOneSetOfIds() {
    onEdt(context -> {
      var overlay = context.overlay("section", () -> overlay());
      var source = line("Deck");
      var error =
          assertThrows(IllegalArgumentException.class, () -> context.profile("section", source));
      assertEquals("Duplicate module contribution ID: section", error.getMessage());
      assertEquals(List.of(), source.reads);
      assertThrows(
          IllegalArgumentException.class, () -> context.overlay("section", () -> overlay()));
      overlay.close();
      var profile = context.profile("section", source);
      assertThrows(
          IllegalArgumentException.class, () -> context.overlay("section", () -> overlay()));
      assertThrows(IllegalArgumentException.class, () -> context.profile("section", line("Other")));
      profile.close();
      assertTrue(source.listeners.isEmpty());
      assertEquals(List.of(), context.profileIds());
      context.overlay("section", () -> overlay());
    });
  }

  @Test
  void aClosedContextClosesItsSources() {
    var source = line("Deck");
    onEdt(context -> {
      context.profile("section", source);
      assertEquals(List.of("profile section"), context.outstandingRegistrations());
    });
    assertTrue(source.listeners.isEmpty());
  }

  private static Viewport.Pickable item(String description, Runnable picked) {
    return new Viewport.Pickable(
        List.of(stroke("cad-selection", "stroke-selection")), description, picked);
  }

  @Test
  void anOverlayItemIsPickedByItsDescription() {
    onEdt(context -> {
      var picked = new java.util.ArrayList<String>();
      context.overlay(
          "supports",
          () ->
              overlay(
                  item("Show support 1", () -> picked.add("1")),
                  item("Show support 2", () -> picked.add("2")),
                  item("Twin", () -> picked.add("twin")),
                  item("Twin", () -> picked.add("twin"))));
      context.pickOverlayItem("supports", "Show support 2");
      assertEquals(List.of("2"), picked);
      var none =
          assertThrows(
              IllegalArgumentException.class,
              () -> context.pickOverlayItem("supports", "Show support 3"));
      assertEquals("0 items of supports are described as Show support 3", none.getMessage());
      assertThrows(
          IllegalArgumentException.class, () -> context.pickOverlayItem("supports", "Twin"));
      assertEquals(List.of("2"), picked);
    });
  }

  @Test
  void anOverlayIsNotPickedWhileTheViewPicksAnElementOrWhenItCannotBeDrawn() {
    onEdt(context -> {
      var picked = new AtomicInteger();
      context.overlay("supports", () -> overlay(item("Show", picked::incrementAndGet)));
      var list = context.controls().referenceList("Members");
      list.setCandidates(List.of(new Controls.Reference("hill", "mound", "", false)));
      list.setPicking(true);
      assertEquals(1, context.pendingPicks().size());
      assertThrows(IllegalStateException.class, () -> context.pickOverlayItem("supports", "Show"));
      context.cancelPicks();
      context.pickOverlayItem("supports", "Show");
      assertEquals(1, picked.get());

      context.overlay(
          "broken",
          () -> overlay(item("Show", picked::incrementAndGet), stroke("nope", "stroke-selection")));
      assertThrows(IllegalArgumentException.class, () -> context.pickOverlayItem("broken", "Show"));
      assertEquals(1, picked.get());
    });
  }

  private static DrawnContributions.Source marked() {
    var source = new DrawnContributions.Source();
    var cells =
        new org.assemblyengine.studio.api.Jobs.Box(
            new org.assemblyengine.studio.api.Jobs.Cell(1, 2, 3),
            new org.assemblyengine.studio.api.Jobs.Cell(4, 5, 6));
    source.markers =
        List.of(
            new ProfileSource.Marker(
                "p1",
                3,
                0,
                4,
                "P1",
                ProfileSource.MarkerState.NORMAL,
                java.util.Optional.of(cells)),
            marker("p2", 8));
    return source;
  }

  @Test
  void aMarkerPickFramesItsCellsAndThenTellsOnlyItsSource() {
    onEdt(context -> {
      var source = marked();
      var other = line("Deck");
      var seen = new java.util.ArrayList<Integer>();
      source.onPick = () -> seen.add(context.framedCells().size());
      context.profile("supports", source);
      context.profile("deck", other);
      context.pickProfileMarker("supports", "p1");
      context.pickProfileMarker("supports", "p2");
      assertEquals(
          List.of(
              new ProfileSource.Pick(3, java.util.Optional.of("p1")),
              new ProfileSource.Pick(8, java.util.Optional.of("p2"))),
          source.picks);
      assertEquals(List.of(), other.picks);
      assertEquals(List.of(1, 1), seen);
      assertEquals(1, context.framedCells().size());
      assertEquals(3, context.framedCells().getFirst().min().z());
    });
  }

  @Test
  void onlyAMarkerTheChartShowsCanBePicked() {
    onEdt(context -> {
      var source = marked();
      source.element = "bridge";
      context.profile("supports", source);
      var hidden =
          assertThrows(
              IllegalStateException.class, () -> context.pickProfileMarker("supports", "p1"));
      assertEquals("The chart doesn't show the profile supports", hidden.getMessage());
      context.select(selected("bridge"));
      var missing =
          assertThrows(
              IllegalArgumentException.class, () -> context.pickProfileMarker("supports", "p9"));
      assertEquals("The profile supports has no marker p9", missing.getMessage());
      var unknown =
          assertThrows(
              IllegalArgumentException.class, () -> context.pickProfileMarker("deck", "p1"));
      assertEquals("No contributed profile: deck", unknown.getMessage());
      assertEquals(List.of(), source.picks);
      assertEquals(List.of(), context.framedCells());
    });
  }

  @Test
  void aDistancePickReachesEverySourceOnTheChart() {
    onEdt(context -> {
      var deck = line("Deck");
      var supports = marked();
      supports.markers = List.of(marker("p1", 14));
      var ground = new DrawnContributions.Source();
      var top = run("Ground", 0, 12).points();
      var bottom = run("Ground", 0, 16).points();
      ground.bands = List.of(new ProfileSource.Band("Ground", top, bottom, ""));
      var away = line("Bore");
      away.element = "tunnel";
      var blank = new DrawnContributions.Source();
      context.profile("deck", deck);
      context.profile("supports", supports);
      context.profile("ground", ground);
      context.profile("away", away);
      context.profile("blank", blank);
      context.pickProfileDistance(16);
      var pick = new ProfileSource.Pick(16, java.util.Optional.empty());
      assertEquals(List.of(pick), deck.picks);
      assertEquals(List.of(pick), supports.picks);
      assertEquals(List.of(pick), ground.picks);
      assertEquals(List.of(), away.picks);
      assertEquals(List.of(), blank.picks);
      assertThrows(IllegalArgumentException.class, () -> context.pickProfileDistance(16.5));
      assertThrows(IllegalArgumentException.class, () -> context.pickProfileDistance(-1));
      assertThrows(IllegalArgumentException.class, () -> context.pickProfileDistance(Double.NaN));
      assertEquals(List.of(pick), deck.picks);
    });
  }

  @Test
  void aSourceClosedByAnEarlierPickHearsNothing() {
    onEdt(context -> {
      var first = line("First");
      var second = line("Second");
      context.profile("first", first);
      var handle = context.profile("second", second);
      first.onPick = handle::close;
      context.pickProfileDistance(1);
      assertEquals(1, first.picks.size());
      assertEquals(List.of(), second.picks);
    });
  }

  @Test
  void anEmptyChartTakesNoDistance() {
    onEdt(context -> {
      context.profile("blank", new DrawnContributions.Source());
      var error = assertThrows(IllegalStateException.class, () -> context.pickProfileDistance(0));
      assertEquals("The chart shows nothing to pick.", error.getMessage());
    });
  }

  @Test
  void theFakeRefusesTheOutOfDateSolveAsTheTestSets() {
    var context = new FakeStudioContext();
    assertThrows(IllegalStateException.class, () -> context.jobs().solveOutOfDate());
    assertThrows(IllegalStateException.class, () -> context.refuseOutOfDateSolve("No."));
    Edt.call(() -> {
      context.refuseOutOfDateSolve("Start the engine first.");
      var error = assertThrows(IllegalStateException.class, () -> context.jobs().solveOutOfDate());
      assertEquals("Start the engine first.", error.getMessage());
      assertEquals(0, context.outOfDateSolves());
      context.refuseOutOfDateSolve(null);
      context.jobs().solveOutOfDate();
      assertEquals(1, context.outOfDateSolves());
      context.close();
      return null;
    });
  }

  @Test
  void aSeeThroughRequestNeedsTheEdt() {
    var context = new FakeStudioContext();
    assertThrows(IllegalStateException.class, () -> context.camera().seeThrough("tunnel"));
    assertEquals(List.of(), context.seeThroughRequests());
  }

  @Test
  void onlyTheCommandsStudioGivesAModuleAreTaken() {
    onEdt(context -> {
      for (var id :
          List.of(
              "kit.new",
              "kit.new-section",
              "kit.duplicate-section",
              "kit.rename-section",
              "kit.delete-section",
              "kit.add-role")) context.runHostAction(id);
      assertEquals(6, context.hostActionRuns().size());
      var error =
          assertThrows(IllegalArgumentException.class, () -> context.runHostAction("file.save"));
      assertEquals("A module can’t run the command file.save", error.getMessage());
      assertThrows(
          IllegalArgumentException.class, () -> context.hostActionUnavailableReason("file.save"));
      assertThrows(
          IllegalArgumentException.class, () -> context.hostActionReason("file.save", "No."));
      assertEquals(6, context.hostActionRuns().size());
    });
  }

  @Test
  void aSignalThatArrivesDuringAReadIsReadNext() {
    onEdt(context -> {
      var source = line("Deck");
      context.profile("section", source);
      context.readProfile("section");
      source.onRead =
          () -> {
            source.onRead = () -> {};
            source.lines = List.of(run("Soffit", 0, 4));
            source.signal();
          };
      source.signal();
      assertEquals("Deck", context.readProfile("section").lines().getFirst().label());
      assertEquals("Soffit", context.readProfile("section").lines().getFirst().label());
    });
  }

  @Test
  void anErrorFromASupplierReachesTheTest() {
    onEdt(context -> {
      var wrong = new AssertionError("Wrong element");
      context.overlay(
          "guide",
          () -> {
            throw wrong;
          });
      var source = line("Deck");
      source.onRead =
          () -> {
            throw wrong;
          };
      context.profile("section", source);
      assertSame(wrong, assertThrows(AssertionError.class, () -> context.readOverlay("guide")));
      assertSame(wrong, assertThrows(AssertionError.class, () -> context.readProfile("section")));
    });
  }

  @Test
  void whatIsPublishedOffTheEventThreadIsRefusedByTheFakeItself() {
    var context = new FakeStudioContext();
    var heard = new AtomicInteger();
    var source = line("Deck");
    Edt.call(() -> {
      context.profile("section", source);
      context.selection().listen(value -> heard.incrementAndGet());
      context.tokens().listen(heard::incrementAndGet);
      context.findings().listen("bridge", value -> heard.incrementAndGet());
      return context.siteFiles().listenDesignChanges(heard::incrementAndGet);
    });
    var event =
        new Viewport.Finished(List.of(), selected(), selected(), java.util.Optional.empty());
    var calls = new java.util.LinkedHashMap<String, Runnable>();
    calls.put("select", () -> context.select(selected("bridge")));
    calls.put("setFindings", () -> context.setFindings(List.of()));
    calls.put("setDesignBuffer", () -> context.setDesignBuffer("site.ae", "x"));
    calls.put("useTheme", () -> context.useTheme("light"));
    calls.put("finishTool", () -> context.finishTool("tool", event));
    calls.forEach((method, call) -> {
      var error = assertThrows(IllegalStateException.class, call::run);
      assertEquals(
          "Call " + method + " on the event thread: it runs the module's listeners.",
          error.getMessage());
    });
    assertEquals(0, heard.get());
    Edt.call(() -> {
      assertEquals("dark", context.theme());
      assertEquals(List.of(), context.selection().current().elements());
      context.close();
      return null;
    });
  }

  @Test
  void oneOfTheItemsThatShareADescriptionIsPickedByItsPlace() {
    onEdt(context -> {
      var picked = new java.util.ArrayList<String>();
      context.overlay(
          "supports",
          () ->
              overlay(
                  item("Twin", () -> picked.add("left")),
                  item("Other", () -> picked.add("other")),
                  item("Twin", () -> picked.add("right"))));
      context.pickOverlayItem("supports", "Twin", 1);
      context.pickOverlayItem("supports", "Twin", 0);
      assertEquals(List.of("right", "left"), picked);
      for (int index : new int[] {-1, 2}) {
        var error =
            assertThrows(
                IllegalArgumentException.class,
                () -> context.pickOverlayItem("supports", "Twin", index));
        assertEquals("supports has no item " + index + " described as Twin", error.getMessage());
      }
    });
  }

  @Test
  void aSwatchStudioWouldDrawNeedsItsLabel() {
    onEdt(context -> {
      var shape =
          new Viewport.Shape(List.of(at(0, 0, 0), at(1, 0, 0), at(1, 0, 1)), "cad-selection");
      var unused = new Viewport.LegendEntry(null, "warning-text");
      context.overlay("quiet", () -> new Viewport.Overlay(List.of(shape), List.of(unused), ""));
      context.readOverlay("quiet");
      var nameless = new Viewport.LegendEntry(null, "cad-selection");
      context.overlay("loud", () -> new Viewport.Overlay(List.of(shape), List.of(nameless), ""));
      var error = assertThrows(NullPointerException.class, () -> context.readOverlay("loud"));
      assertEquals("Overlay legend label is null.", error.getMessage());
    });
  }

  @Test
  void aSelectionListenerReadsTheSelectionItHearsOf() {
    onEdt(context -> {
      var heard = new java.util.ArrayList<Object>();
      context.selection().listen(value -> heard.add(context.selection().current()));
      var next = selected("bridge");
      context.select(next);
      assertEquals(List.of(next), heard);
    });
  }
}
