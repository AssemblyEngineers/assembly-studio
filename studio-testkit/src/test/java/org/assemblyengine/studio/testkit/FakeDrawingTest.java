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

import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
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
  void aSourceIsReadAtRegistrationAndAgainOnlyAfterItSignals() {
    onEdt(context -> {
      var source = line("Deck");
      source.sideOn = true;
      context.profile("section", source);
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
  void aSourceRegisteredOffTheEdtIsFirstReadWhenAsked() {
    var context = new FakeStudioContext();
    var source = line("Deck");
    context.profile("section", source);
    assertEquals(List.of("listen"), source.reads);
    context.select(selected("bridge"));
    assertEquals(List.of("listen"), source.reads);
    assertThrows(IllegalStateException.class, () -> context.readProfile("section"));
    assertThrows(IllegalStateException.class, () -> context.readOverlay("section"));
    assertThrows(IllegalStateException.class, context::shownProfileIds);
    Edt.call(() -> {
      assertEquals("Deck", context.readProfile("section").lines().getFirst().label());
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
}
