package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProfileSource.Band;
import org.assemblyengine.studio.api.ProfileSource.Line;
import org.assemblyengine.studio.api.ProfileSource.Marker;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.api.ProfileSource.Pick;
import org.assemblyengine.studio.api.ProfileSource.Point;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Bands, markers, the selection line and the pointer on the profile chart.
class ProfileChartTest {
  private static final int WIDTH = 800;
  private static final int HEIGHT = 360;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void bandsAreTranslucentAndLieUnderEachOtherAndTheLines(Theme theme) throws Exception {
    onEdt(
        theme,
        () -> {
          var ground = band("Ground", 60, 0, "earth-fill");
          var water = band("Water", 30, 0, "cad-axis-z");
          var view =
              view(new Sheet().bands(ground, water).lines(line("Deck", 20)).data(pick -> {}));
          var shot = paint(view);
          var plot = view.chart().layoutPainted().plot();
          int x = (int) plot.x(52);
          int canvas = StudioTheme.color("surface-canvas").getRGB();
          int groundOnly = shot.getRGB(x, (int) plot.y(45));
          int both = shot.getRGB(x, (int) plot.y(10));
          assertNotEquals(canvas, groundOnly, "the band is filled");
          assertNotEquals(
              StudioTheme.color("earth-fill").getRGB(), groundOnly, "and lets the canvas through");
          assertNotEquals(groundOnly, both, "a band over a band can be told apart");
          assertNotEquals(StudioTheme.color("cad-axis-z").getRGB(), both);
          int deck = (int) Math.floor(plot.y(20));
          assertTrue(
              has(shot, rgb("accent-text"), x, deck - 1, deck + 1),
              "a line is drawn over the bands in its full color");
          assertEquals("1 profile line, 2 bands.", view.summary());
          assertEquals(
              "Deck, Ground, Water", view.getAccessibleContext().getAccessibleDescription());
        });
  }

  @Test
  void aBandIsFilledWhereBothItsRunsHaveAValue() throws Exception {
    var run = List.of(new Point(0, 0), new Point(10, 10), new Point(10, 20), new Point(30, 20));
    assertEquals(
        List.of(new Point(5, 5), new Point(10, 10), new Point(10, 20), new Point(20, 20)),
        ProfilePainter.clip(run, 5, 20));
    assertEquals(List.of(new Point(2, 2), new Point(4, 4)), ProfilePainter.clip(run, 2, 4));
    assertEquals(run, ProfilePainter.clip(run, 0, 30));

    // The lower run starts later and ends sooner than the upper one.
    var upper = List.of(new Point(0, 20), new Point(100, 20));
    var lower = List.of(new Point(40, 0), new Point(80, 0));
    onEdt(
        Theme.DARK,
        () -> {
          var view =
              view(
                  new Sheet()
                      .bands(new Band("Ground", upper, lower, "earth-fill"))
                      .data(pick -> {}));
          var shot = paint(view);
          var plot = view.chart().layoutPainted().plot();
          int y = (int) plot.y(17);
          int canvas = rgb("surface-canvas");
          assertNotEquals(
              canvas, shot.getRGB((int) plot.x(63), y), "filled where both have a value");
          assertEquals(canvas, shot.getRGB((int) plot.x(23), y), "empty before the lower run");
          assertEquals(canvas, shot.getRGB((int) plot.x(93), y), "and after it");
        });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void eachMarkerStateHasItsOwnShape(Theme theme) throws Exception {
    onEdt(
        theme,
        () -> {
          var shapes = new ArrayList<boolean[]>();
          for (var state : MarkerState.values()) {
            var view = view(new Sheet().markers(marker("m", 50, state)).data(pick -> {}));
            var shot = paint(view);
            var hit = view.chart().layoutPainted().markers().getFirst();
            shapes.add(mask(shot, hit.x(), hit.y(), 9));
            var stem = new ArrayList<Boolean>();
            var plot = view.chart().layoutPainted().plot();
            for (int y = hit.y() + 12; y < (int) plot.y(10) - 4; y++)
              stem.add(
                  shot.getRGB(hit.x(), y)
                      == StudioTheme.color(ProfileMarkers.color(state)).getRGB());
            assertEquals(
                state == MarkerState.SKIPPED,
                stem.contains(false),
                "only a skipped marker's stem is dashed: " + state);
            assertTrue(stem.contains(true), "the stem is drawn: " + state);
          }
          for (int i = 0; i < shapes.size(); i++)
            for (int j = i + 1; j < shapes.size(); j++)
              assertFalse(
                  Arrays.equals(shapes.get(i), shapes.get(j)),
                  "shapes " + MarkerState.values()[i] + " and " + MarkerState.values()[j]);
        });
  }

  @Test
  void aLabelThatWouldCoverAnotherIsLeftOutAndTheReadoutKeepsIt() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var view =
              view(
                  new Sheet()
                      .markers(
                          marker("a", 50, MarkerState.NORMAL),
                          marker("b", 51, MarkerState.WARNING),
                          marker("c", 90, MarkerState.NORMAL))
                      .data(pick -> {}));
          paint(view);
          var hits = view.chart().layoutPainted().markers();
          assertEquals(3, hits.size(), "no marker is left out");
          assertTrue(hits.get(0).label() == null, "the plain label gives way to the warning's");
          assertTrue(hits.get(1).label() != null);
          assertTrue(hits.get(2).label() != null);
          var plot = view.chart().layoutPainted().plot();
          assertEquals(
              List.of("Label a", "0+050.0 · Y 10 to 40"),
              view.chart().readout(hits.get(0).x() - 3, (int) plot.y(20)));
          assertEquals(
              "Label b · Warning",
              view.chart().readout(hits.get(1).x() + 3, (int) plot.y(20)).getFirst());
        });
  }

  @Test
  void aLabelAtTheStartOfTheSectionStaysClearOfTheHeightNumbers() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var first = new Marker("a", 0, 10, 40, "West abutment", MarkerState.NORMAL);
          var view = view(new Sheet().lines(line("Deck", 20)).markers(first).data(pick -> {}));
          paint(view);
          var layout = view.chart().layoutPainted();
          var label = layout.markers().getFirst().label();
          assertNotNull(label, "it moves aside and is not left out");
          assertEquals(layout.plot().left(), label.x, "the numbers are left of the plot");
        });
  }

  @Test
  void aLabelThatWouldCoverAnotherMarkersHeadIsLeftOut() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          // The second head stands just over the first, where the first label would go.
          var low = new Marker("a", 50, 0, 20, "West abutment", MarkerState.WARNING);
          var high = new Marker("b", 53, 0, 24, "B", MarkerState.NORMAL);
          var view =
              view(
                  new Sheet()
                      .lines(line("Deck", 0), line("Sky", 60))
                      .markers(low, high)
                      .data(pick -> {}));
          paint(view);
          var hits = view.chart().layoutPainted().markers();
          assertNull(hits.get(0).label());
          assertNotNull(hits.get(1).label());
        });
  }

  @Test
  void aClickOnAHeadPicksThatHeadAndTheTopOneWhereTwoOverlap() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var picked = new ArrayList<String>();
          var tall = new Marker("tall", 50, 0, 40, "T", MarkerState.NORMAL);
          var small = new Marker("short", 50.5, 0, 20, "S", MarkerState.NORMAL);
          var over = new Marker("over", 80, 0, 40, "O", MarkerState.NORMAL);
          var under = new Marker("under", 80.5, 0, 40, "U", MarkerState.NORMAL);
          var view =
              view(
                  new Sheet()
                      .lines(line("Deck", 0), line("Sky", 60))
                      .markers(tall, small, under, over)
                      .data(pick -> picked.add(pick.marker().orElse(""))));
          paint(view);
          var chart = view.chart();
          var plot = chart.layoutPainted().plot();
          // Inside the short head, and nearer to the tall marker's stem than to its own.
          click(chart, (int) Math.round(plot.x(50)) + 1, (int) Math.round(plot.y(20)));
          assertEquals(List.of("short"), picked);

          picked.clear();
          // Inside both heads, and nearer to the stem of the one underneath.
          click(chart, (int) Math.round(plot.x(80.5)), (int) Math.round(plot.y(40)));
          assertEquals(List.of("over"), picked, "the head drawn on top");
        });
  }

  @Test
  void onAStemSharedByTwoMarkersTheNearerHeadIsPicked() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var picked = new ArrayList<String>();
          var pier = new Marker("pier", 50, 0, 40, "Pier", MarkerState.NORMAL);
          var bearing = new Marker("bearing", 50, 0, 20, "Bearing", MarkerState.NORMAL);
          var view =
              view(
                  new Sheet()
                      .lines(line("Deck", 0), line("Sky", 60))
                      .markers(pier, bearing)
                      .data(pick -> picked.add(pick.marker().orElse(""))));
          paint(view);
          var chart = view.chart();
          var plot = chart.layoutPainted().plot();
          click(chart, (int) plot.x(50), (int) plot.y(12));
          click(chart, (int) plot.x(50), (int) plot.y(35));
          assertEquals(List.of("bearing", "pier"), picked);
        });
  }

  @Test
  void pastTheEndOfASideOnSectionThereIsNothingToReadOrPick() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var picked = new ArrayList<Pick>();
          var ground = new Line("Ground", List.of(new Point(0, 0), new Point(200, 0)));
          var deck = new Line("Deck", List.of(new Point(0, 40), new Point(200, 40)));
          var view = view(new Sheet().lines(ground, deck).at(250).sideOn().data(picked::add));
          view.setSize(1200, 190);
          var shot = paint(view);
          var chart = view.chart();
          var plot = chart.layoutPainted().plot();
          int end = (int) Math.round(plot.x(200));
          int y = (int) plot.y(20);
          assertTrue(end + 100 < plot.right(), "the axis goes on past the section");

          click(chart, end + 40, y);
          assertEquals(List.of(), picked);
          assertEquals(List.of(), chart.readout(end + 40, y));
          for (int x = end + 2; x < view.getWidth(); x++)
            assertNotEquals(rgb("cad-selection"), shot.getRGB(x, y), "no selection line at " + x);

          click(chart, end, y);
          assertEquals(200, picked.getFirst().distance(), 0.5);
          assertTrue(picked.getFirst().distance() <= 200);
        });
  }

  @Test
  void theReadoutGivesTheStationAndTheHeightUnderThePointer() throws Exception {
    assertEquals("0+000.0", ProfileChart.station(0));
    assertEquals("0+042.5", ProfileChart.station(42.5));
    assertEquals("1+234.5", ProfileChart.station(1234.5));
    assertEquals("1+000.0", ProfileChart.station(999.97));
    onEdt(
        Theme.DARK,
        () -> {
          var view = view(new Sheet().lines(line("Deck", 20), line("Ground", 0)).data(pick -> {}));
          paint(view);
          var chart = view.chart();
          var plot = chart.layoutPainted().plot();
          int x = (int) plot.x(25);
          int y = (int) plot.y(10);
          var expected =
              ProfileChart.station(plot.distanceAt(x))
                  + " · Y "
                  + String.format(java.util.Locale.ROOT, "%.1f", plot.heightAt(y));
          assertEquals(List.of(expected), chart.readout(x, y));
          assertEquals(25, plot.distanceAt(x), 0.2);
          assertEquals(10, plot.heightAt(y), 0.2);
          assertEquals(List.of(), chart.readout(2, 2), "nothing to read outside the plot");
        });
  }

  @Test
  void movingThePointerDrawsOnlyTheReadoutAndNewDataDrawsAgain() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var view = view(new Sheet().lines(line("Deck", 20), line("Ground", 0)).data(pick -> {}));
          var before = paint(view);
          var chart = view.chart();
          assertEquals(1, chart.renders());
          var plot = chart.layoutPainted().plot();
          for (int i = 0; i < 20; i++) {
            move(chart, (int) plot.x(10 + i), (int) plot.y(10));
            paint(view);
          }
          assertEquals(1, chart.renders(), "hover copies what is already drawn");
          var hovered = paint(view);
          assertNotEquals(
              before.getRGB((int) plot.x(29), (int) plot.y(5)),
              hovered.getRGB((int) plot.x(29), (int) plot.y(5)),
              "the crosshair follows the pointer");
          exit(chart);
          var after = paint(view);
          assertArrayEquals(pixels(before), pixels(after), "and goes with it");

          view.show(List.of(new Sheet().lines(line("Deck", 25)).data(pick -> {})));
          paint(view);
          assertEquals(2, chart.renders(), "new data is drawn again");
          view.setSize(WIDTH - 40, HEIGHT);
          paint(view);
          assertEquals(3, chart.renders(), "a new size is drawn again");
          StudioTheme.install(Theme.LIGHT);
          paint(view);
          assertEquals(4, chart.renders(), "a new theme is drawn again");
          var dense =
              new BufferedImage(2 * view.getWidth(), 2 * HEIGHT, BufferedImage.TYPE_INT_RGB);
          var g = dense.createGraphics();
          g.scale(2, 2);
          view.paint(g);
          g.dispose();
          assertEquals(5, chart.renders(), "a new display scale is drawn again");
        });
  }

  @Test
  void theSelectedDistanceIsMarkedUpToTheEndOfTheSection() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          int color = StudioTheme.color("cad-selection").getRGB();
          var view =
              view(new Sheet().lines(line("Deck", 20), line("Ground", 0)).at(40).data(pick -> {}));
          var shot = paint(view);
          var plot = view.chart().layoutPainted().plot();
          assertEquals(color, shot.getRGB((int) Math.round(plot.x(40)), (int) plot.y(10)));

          view.show(
              List.of(
                  new Sheet().lines(line("Deck", 20), line("Ground", 0)).at(102).data(pick -> {})));
          shot = paint(view);
          for (int x = 0; x < WIDTH; x++)
            assertNotEquals(color, shot.getRGB(x, (int) plot.y(10)), "past the end, at " + x);
        });
  }

  @Test
  void theSelectionLineBreaksAtALabelItWouldCross() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var view =
              view(
                  new Sheet()
                      .lines(line("Deck", 60))
                      .markers(marker("p1", 40, MarkerState.NORMAL))
                      .at(40)
                      .data(pick -> {}));
          var shot = paint(view);
          var layout = view.chart().layoutPainted();
          var label = layout.markers().getFirst().label();
          int column = (int) Math.round(layout.plot().x(40));
          assertFalse(
              has(shot, rgb("cad-selection"), column, label.y, label.y + label.height - 1),
              "the letters are clear of the line");
          assertTrue(
              has(shot, rgb("cad-selection"), column, layout.plot().top(), label.y - 1),
              "which goes on above them");
        });
  }

  @Test
  void aClickPicksAMarkerForItsSourceAndADistanceForEverySource() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var events = new ArrayList<String>();
          var cells = new Jobs.Box(new Jobs.Cell(1, 2, 3), new Jobs.Cell(4, 5, 6));
          var support = new Marker("s1", 50, 10, 40, "P1", MarkerState.NORMAL, Optional.of(cells));
          var view =
              view(
                  new Sheet().markers(support).data(pick -> events.add("bridge " + pick)),
                  new Sheet().lines(line("Ground", 0)).data(pick -> events.add("ground " + pick)));
          view.onFrame((box, then) -> {
            events.add("frame " + box);
            then.run();
          });
          paint(view);
          var chart = view.chart();
          var plot = chart.layoutPainted().plot();
          click(chart, (int) plot.x(50), (int) plot.y(20));
          assertEquals(
              List.of("frame " + cells, "bridge " + new Pick(50, Optional.of("s1"))),
              events,
              "the box is framed first, so a source's own camera request wins");

          events.clear();
          int x = (int) plot.x(80);
          click(chart, x, (int) plot.y(20));
          var at = new Pick(plot.distanceAt(x), Optional.empty());
          assertEquals(List.of("bridge " + at, "ground " + at), events);

          events.clear();
          press(chart, x, (int) plot.y(20), MouseEvent.BUTTON1);
          release(chart, x + 30, (int) plot.y(20), MouseEvent.BUTTON1);
          press(chart, x, (int) plot.y(20), MouseEvent.BUTTON3);
          release(chart, x, (int) plot.y(20), MouseEvent.BUTTON3);
          click(chart, 2, 2);
          chart.dispatchEvent(
              new MouseEvent(
                  chart,
                  MouseEvent.MOUSE_PRESSED,
                  0,
                  InputEvent.BUTTON1_DOWN_MASK | InputEvent.CTRL_DOWN_MASK,
                  x,
                  (int) plot.y(20),
                  1,
                  true,
                  MouseEvent.BUTTON1));
          release(chart, x, (int) plot.y(20), MouseEvent.BUTTON1);
          assertEquals(
              List.of(),
              events,
              "a drag, another button, the margin and a menu click pick nothing");
        });
  }

  @Test
  void aPaneReadsEveryPartAndHandsAPickBackWhileTheSourceIsThere() throws Exception {
    var picks = new ArrayList<Pick>();
    var support = marker("s1", 50, MarkerState.MOVED);
    var source =
        new ProfileSource() {
          @Override
          public List<Line> lines() {
            return List.of();
          }

          @Override
          public List<Marker> markers() {
            return List.of(support);
          }

          @Override
          public OptionalDouble selectedAt() {
            return OptionalDouble.of(50);
          }

          @Override
          public void picked(Pick pick) {
            picks.add(pick);
          }

          @Override
          public Registration listen(Runnable changed) {
            return () -> {};
          }
        };
    onEdt(
        Theme.DARK,
        () -> {
          var pane = new View3dPane(new TestScene(), text -> {});
          try {
            var registration = pane.extensionProfile("bridge", source);
            var view = pane.profileView();
            assertFalse(view.showsEmpty(), "markers alone are a chart");
            assertEquals("1 marker.", view.summary());
            var data = view.shown().getFirst();
            assertEquals(List.of(support), data.markers());
            assertEquals(OptionalDouble.of(50), data.selectedAt());
            view.pickMarker(data, support);
            assertEquals(List.of(new Pick(50, Optional.of("s1"))), picks);

            registration.close();
            assertTrue(view.showsEmpty());
            view.pickMarker(data, support);
            assertEquals(1, picks.size(), "a pick from before the source went reaches nothing");
          } finally {
            pane.close();
          }
        });
  }

  @Test
  void theChartFollowsTheSelectedElementAndKeepsTheLastOne() throws Exception {
    var bridge = new Tied("bridge", "Deck");
    var tunnel = new Tied("tunnel", "Cover");
    var ground = new Tied(null, "Ground");
    onEdt(
        Theme.DARK,
        () -> {
          var pane = new View3dPane(new TestScene(), text -> {});
          try {
            pane.extensionProfile("bridge", bridge);
            var view = pane.profileView();
            assertTrue(view.showsEmpty(), "nothing is selected yet");
            assertEquals("Select an element that has a profile.", view.summary());

            pane.selectElement("tunnel");
            assertTrue(view.showsEmpty(), "no source names the tunnel yet");
            pane.extensionProfile("tunnel", tunnel);
            assertEquals(List.of("Cover"), labels(view), "the selected element's source arrived");

            pane.extensionProfile("ground", ground);
            assertEquals(List.of("Cover", "Ground"), labels(view));
            pane.selectElement("bridge");
            assertEquals(List.of("Deck", "Ground"), labels(view));
            pane.selectElement("chimney");
            assertEquals(List.of("Deck", "Ground"), labels(view), "no source names it");
            pane.selectElement(null);
            assertEquals(List.of("Deck", "Ground"), labels(view), "nothing is selected");
            pane.selectElement("tunnel");
            assertEquals(List.of("Cover", "Ground"), labels(view));
          } finally {
            pane.close();
          }
        });
  }

  @Test
  void pickingAMarkerFramesItsCellsInTheSceneAndThenTellsTheSource() throws Exception {
    var box = new Jobs.Box(new Jobs.Cell(200, 10, 300), new Jobs.Cell(203, 14, 303));
    var support = new Marker("s1", 50, 10, 40, "P1", MarkerState.NORMAL, Optional.of(box));
    var seen = new ArrayList<ViewMode>();
    var holder = new View3dPane[1];
    var source =
        new Tied(null, "Deck") {
          @Override
          public List<Marker> markers() {
            return List.of(support);
          }

          @Override
          public void picked(Pick pick) {
            seen.add(holder[0].mode());
          }
        };
    onEdt(
        Theme.DARK,
        () -> {
          var pane = new View3dPane(new TestScene(), text -> {});
          holder[0] = pane;
          try {
            pane.extensionProfile("bridge", source);
            pane.setMode(ViewMode.PROFILE);
            pane.setSize(WIDTH, 600);
            layout(pane);
            var view = pane.profileView();
            paint(view);
            var before = pane.camera();
            var hit = view.chart().layoutPainted().markers().getFirst();
            click(view.chart(), hit.x(), hit.y());
            assertEquals(ViewMode.SCENE, pane.mode());
            assertEquals(List.of(ViewMode.SCENE), seen, "the source hears of it after the framing");
            var after = pane.camera();
            assertNotEquals(before, after);
            pane.moveTo(before);
            pane.frameFinding(new SliceSource.Extent(200, 10, 300, 203, 14, 303));
            assertEquals(pane.camera(), after, "the marker's cells were framed");
          } finally {
            pane.close();
          }
        });
  }

  @Test
  void aPickFromBeforeTheSourceWentLeavesTheViewWhereItWas() throws Exception {
    var box = new Jobs.Box(new Jobs.Cell(200, 10, 300), new Jobs.Cell(203, 14, 303));
    var support = new Marker("s1", 50, 10, 40, "P1", MarkerState.NORMAL, Optional.of(box));
    var source =
        new Tied(null, "Deck") {
          @Override
          public List<Marker> markers() {
            return List.of(support);
          }
        };
    onEdt(
        Theme.DARK,
        () -> {
          var pane = new View3dPane(new TestScene(), text -> {});
          try {
            var registration = pane.extensionProfile("bridge", source);
            pane.setMode(ViewMode.PROFILE);
            pane.setSize(WIDTH, 600);
            layout(pane);
            var data = pane.profileView().shown().getFirst();
            var before = pane.camera();
            registration.close();
            pane.profileView().pickMarker(data, support);
            assertEquals(ViewMode.PROFILE, pane.mode());
            assertEquals(before, pane.camera());
          } finally {
            pane.close();
          }
        });
  }

  @Test
  void theKeyboardPickerListsTheMarkersAlongTheSectionAndPicksOne() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var events = new ArrayList<String>();
          var cells = new Jobs.Box(new Jobs.Cell(1, 2, 3), new Jobs.Cell(4, 5, 6));
          var late = new Marker("p1", 80, 10, 40, "Late", MarkerState.NORMAL, Optional.of(cells));
          var early = marker("p1", 20, MarkerState.SKIPPED);
          var view =
              view(
                  new Sheet().markers(late).data(pick -> events.add("first " + pick)),
                  new Sheet().markers(early).data(pick -> events.add("second " + pick)));
          view.onFrame((box, then) -> {
            events.add("frame " + box);
            then.run();
          });
          assertEquals(
              List.of("0+020.0 · Skipped", "0+080.0"),
              view.markerChoices().stream().map(ProfileView.MarkerChoice::where).toList());
          assertEquals(
              2,
              view.markerChoices().stream().map(ProfileView.MarkerChoice::key).distinct().count(),
              "two sources may use one id");

          var picker = view.markerPicker();
          picker.chooseSelected();
          assertEquals(List.of("second " + new Pick(20, Optional.of("p1"))), events);

          events.clear();
          var search = (JTextField) named(picker, "profileMarkerSearch");
          search.setText("late");
          picker.chooseSelected();
          assertEquals(
              List.of("frame " + cells, "first " + new Pick(80, Optional.of("p1"))), events);
        });
  }

  @Test
  void aChartWithNoMarkersSaysWhyNoneCanBePicked() throws Exception {
    onEdt(
        Theme.DARK,
        () -> {
          var pane = new View3dPane(new TestScene(), text -> {});
          try {
            pane.extensionProfile("bridge", new Tied(null, "Deck"));
            assertEquals(
                "The profile has no markers to pick.", pane.profileMarkerUnavailableReason());
          } finally {
            pane.close();
          }
        });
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

  private static List<String> labels(ProfileView view) {
    return view.series().stream().map(ProfileView.Series::label).toList();
  }

  /// A source of one line that may name an element.
  private static class Tied implements ProfileSource {
    private final String element;
    private final String label;

    Tied(String element, String label) {
      this.element = element;
      this.label = label;
    }

    @Override
    public List<Line> lines() {
      return List.of(line(label, 20));
    }

    @Override
    public Optional<String> element() {
      return Optional.ofNullable(element);
    }

    @Override
    public Registration listen(Runnable changed) {
      return () -> {};
    }
  }

  private static ProfileView view(ProfileData... data) {
    var view = new ProfileView();
    view.show(List.of(data));
    view.setSize(WIDTH, HEIGHT);
    return view;
  }

  private static BufferedImage paint(ProfileView view) {
    layout(view);
    var shot = new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = shot.createGraphics();
    try {
      view.paint(g);
    } finally {
      g.dispose();
    }
    return shot;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static int[] pixels(BufferedImage image) {
    return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
  }

  /// Which pixels around a point differ from the canvas and the grid.
  private static boolean[] mask(BufferedImage shot, int x, int y, int reach) {
    var mask = new boolean[(2 * reach + 1) * (2 * reach + 1)];
    var empty = List.of(rgb("surface-canvas"), rgb("cad-grid-minor"), rgb("cad-grid-major"));
    int i = 0;
    for (int dy = -reach; dy <= reach; dy++)
      for (int dx = -reach; dx <= reach; dx++) {
        var color = new Color(shot.getRGB(x + dx, y + dy));
        mask[i++] = !empty.contains(color.getRGB());
      }
    return mask;
  }

  private static boolean has(BufferedImage shot, int color, int x, int from, int to) {
    for (int y = from; y <= to; y++) if (shot.getRGB(x, y) == color) return true;
    return false;
  }

  private static int rgb(String token) {
    return StudioTheme.color(token).getRGB();
  }

  static void move(Component target, int x, int y) {
    send(target, MouseEvent.MOUSE_MOVED, x, y, MouseEvent.NOBUTTON);
  }

  private static void exit(Component target) {
    send(target, MouseEvent.MOUSE_EXITED, -1, -1, MouseEvent.NOBUTTON);
  }

  static void click(Component target, int x, int y) {
    press(target, x, y, MouseEvent.BUTTON1);
    release(target, x, y, MouseEvent.BUTTON1);
  }

  private static void press(Component target, int x, int y, int button) {
    send(target, MouseEvent.MOUSE_PRESSED, x, y, button);
  }

  private static void release(Component target, int x, int y, int button) {
    send(target, MouseEvent.MOUSE_RELEASED, x, y, button);
  }

  private static void send(Component target, int id, int x, int y, int button) {
    int down = button == MouseEvent.BUTTON1 ? InputEvent.BUTTON1_DOWN_MASK : 0;
    target.dispatchEvent(
        new MouseEvent(target, id, System.currentTimeMillis(), down, x, y, 1, false, button));
  }

  private static Line line(String label, double height) {
    return new Line(label, List.of(new Point(0, height), new Point(100, height)));
  }

  private static Band band(String label, double upper, double lower, String color) {
    return new Band(
        label,
        List.of(new Point(0, upper), new Point(100, upper)),
        List.of(new Point(0, lower), new Point(100, lower)),
        color);
  }

  private static Marker marker(String id, double distance, MarkerState state) {
    return new Marker(id, distance, 10, 40, "Label " + id, state);
  }

  private static void onEdt(Theme theme, Runnable test) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      test.run();
    });
  }

  /// One source's snapshot.
  private static final class Sheet {
    private List<Line> lines = List.of();
    private List<Band> bands = List.of();
    private List<Marker> markers = List.of();
    private OptionalDouble at = OptionalDouble.empty();
    private boolean sideOn;

    Sheet lines(Line... next) {
      lines = List.of(next);
      return this;
    }

    Sheet bands(Band... next) {
      bands = List.of(next);
      return this;
    }

    Sheet markers(Marker... next) {
      markers = List.of(next);
      return this;
    }

    Sheet at(double distance) {
      at = OptionalDouble.of(distance);
      return this;
    }

    Sheet sideOn() {
      sideOn = true;
      return this;
    }

    ProfileData data(java.util.function.Consumer<ProfileSource.Pick> picked) {
      return new ProfileData(
          ProfileView.Series.group(lines, sideOn),
          bands,
          markers,
          sideOn,
          Optional.empty(),
          at,
          () -> true,
          picked);
    }
  }
}
