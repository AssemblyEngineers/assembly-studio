package org.assemblyengine.studio.view3d;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Graphics;
import java.awt.GridBagLayout;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// A vertical section whose lines, bands and markers share the same distance and height axes. With
/// nothing to draw, the empty state takes the place of the chart. Everything runs on the event
/// thread.
final class ProfileView extends StudioPanel {
  private static final String CHART = "chart";
  private static final String EMPTY = "empty";

  private final ProfileChart chart = new ProfileChart(this);
  private final JPanel cards = new StudioPanel(new CardLayout());
  private List<ProfileData> shown = List.of();
  private BiConsumer<Jobs.Box, Runnable> frame = (cells, then) -> then.run();
  private final JLabel emptyTitle = Ui.title("");
  private final JLabel emptyText = Ui.small("", "text-secondary");
  private boolean awaitsSelection;
  private final javax.swing.JButton emptyAction = Buttons.secondary("Show 3D view");
  private @Nullable Runnable fix;

  ProfileView() {
    super(new BorderLayout());
    StudioTheme.bg(this, "surface-canvas");
    var empty = new StudioPanel(new GridBagLayout());
    empty.setOpaque(false);
    var stack = new StudioPanel();
    stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
    stack.setOpaque(false);
    emptyTitle.setAlignmentX(CENTER_ALIGNMENT);
    emptyText.setAlignmentX(CENTER_ALIGNMENT);
    stack.add(emptyTitle);
    stack.add(javax.swing.Box.createVerticalStrut(StudioTheme.px("space-4")));
    stack.add(emptyText);
    emptyAction.setAlignmentX(CENTER_ALIGNMENT);
    emptyAction.putClientProperty("studio.actionId", "scene.mode-3d");
    emptyAction.setVisible(false);
    // The button shows only once onEmptyAction has given it something to run.
    emptyAction.addActionListener(event -> Objects.requireNonNull(fix).run());
    stack.add(javax.swing.Box.createVerticalStrut(StudioTheme.px("space-8")));
    stack.add(emptyAction);
    empty.add(stack);
    cards.add(chart, CHART);
    cards.add(empty, EMPTY);
    add(cards, BorderLayout.CENTER);
    getAccessibleContext().setAccessibleName(ViewMode.PROFILE.label());
    // The view takes the focus in the normal traversal so its menu has a keyboard path: the pane
    // opens it on Shift+F10 and the Context Menu key while the view has the focus.
    setFocusable(true);
    addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            repaint();
          }

          @Override
          public void focusLost(FocusEvent event) {
            repaint();
          }
        });
    show(List.of());
  }

  /// Draws the focus ring over the chart, which fills the whole view, while the view has the focus.
  @Override
  protected void paintChildren(Graphics graphics) {
    super.paintChildren(graphics);
    if (isFocusOwner()) paintFocusRing(graphics, getWidth(), getHeight());
  }

  /// The ring the view draws inside its edge while it has the focus.
  static void paintFocusRing(Graphics graphics, int width, int height) {
    int stroke = UIScale.scale(StudioTheme.px("stroke-focus"));
    graphics.setColor(StudioTheme.color("focus-ring"));
    graphics.fillRect(0, 0, width, stroke);
    graphics.fillRect(0, height - stroke, width, stroke);
    graphics.fillRect(0, 0, stroke, height);
    graphics.fillRect(width - stroke, 0, stroke, height);
  }

  void onEmptyAction(Runnable action) {
    fix = action;
    emptyAction.setVisible(true);
  }

  /// One legend entry. `sideOn` says its source asked to be drawn at one scale on both axes.
  record Series(String label, List<ProfileSource.Line> runs, boolean sideOn) {
    Series(String label, List<ProfileSource.Line> runs) {
      this(label, runs, false);
    }

    static List<Series> group(List<ProfileSource.Line> runs) {
      return group(runs, false);
    }

    static List<Series> group(List<ProfileSource.Line> runs, boolean sideOn) {
      var groups = new LinkedHashMap<String, List<ProfileSource.Line>>();
      for (var run : runs)
        groups.computeIfAbsent(run.label(), ignored -> new ArrayList<>()).add(run);
      return groups.entrySet().stream()
          .map(group -> new Series(group.getKey(), List.copyOf(group.getValue()), sideOn))
          .toList();
    }
  }

  /// Whether the chart is drawn side on: every source drawn asked for it, so a block along is as
  /// long as a block up and a structure keeps its shape.
  boolean sideOn() {
    return !shown.isEmpty() && shown.stream().allMatch(ProfileData::sideOn);
  }

  /// Draws what these sources supplied, without merging series from separate sources. Sources with
  /// nothing to draw are dropped, so that a chart of none shows the empty state.
  void show(List<ProfileData> next) {
    show(next, false);
  }

  /// @param waiting whether there is something to draw once an element is selected, which the empty
  ///   state then asks for
  void show(List<ProfileData> next, boolean waiting) {
    awaitsSelection = waiting;
    emptyTitle.setText(waiting ? "No profile shown" : "No profile lines");
    emptyText.setText(
        waiting
            ? "Select an element that has a profile."
            : "This design has no profile lines to show.");
    shown = next.stream().filter(ProfileData::draws).toList();
    getAccessibleContext().setAccessibleDescription(description());
    ((CardLayout) cards.getLayout()).show(cards, shown.isEmpty() ? EMPTY : CHART);
    chart.setData(shown);
  }

  /// The legend's labels and the number of markers, for a reader who does not see the chart.
  private @Nullable String description() {
    var legend = new StringJoiner(", ");
    for (var entry : series()) legend.add(entry.label());
    bandLabels().forEach(legend::add);
    int markers = markerCount();
    if (markers > 0) legend.add(markers + (markers == 1 ? " marker" : " markers"));
    return shown.isEmpty() ? null : legend.toString();
  }

  /// What the chart holds, in a sentence for the readout.
  String summary() {
    if (shown.isEmpty())
      return awaitsSelection ? "Select an element that has a profile." : "No profile lines.";
    var parts = new StringJoiner(", ", "", ".");
    int lines = series().size();
    if (lines > 0) parts.add(lines == 1 ? "1 profile line" : lines + " profile lines");
    long bands = bandLabels().count();
    if (bands > 0) parts.add(bands == 1 ? "1 band" : bands + " bands");
    int markers = markerCount();
    if (markers > 0) parts.add(markers == 1 ? "1 marker" : markers + " markers");
    return parts.toString();
  }

  private Stream<String> bandLabels() {
    return shown.stream()
        .flatMap(data -> data.bands().stream().map(ProfileSource.Band::label).distinct());
  }

  private int markerCount() {
    return shown.stream().mapToInt(data -> data.markers().size()).sum();
  }

  List<ProfileData> shown() {
    return shown;
  }

  List<Series> series() {
    return shown.stream().flatMap(data -> data.series().stream()).toList();
  }

  /// Takes the cells of each marker picked, and what to run once they are framed. That tells the
  /// marker's source, so a camera move the source asks for is not framed over.
  void onFrame(BiConsumer<Jobs.Box, Runnable> action) {
    frame = action;
  }

  /// A marker the chart shows, with the source that supplied it.
  ///
  /// @param key tells it from a marker of another source with the same id
  record MarkerChoice(String key, ProfileData source, ProfileSource.Marker marker) {
    String where() {
      var at = ProfileChart.station(marker.distance());
      return marker.state() == ProfileSource.MarkerState.NORMAL
          ? at
          : at + " · " + ProfileChart.stateName(marker.state());
    }
  }

  /// The markers on the chart, from the start of the section to its end.
  List<MarkerChoice> markerChoices() {
    var choices = new ArrayList<MarkerChoice>();
    for (int i = 0; i < shown.size(); i++) {
      var data = shown.get(i);
      for (var marker : data.markers())
        choices.add(new MarkerChoice(i + "|" + marker.id(), data, marker));
    }
    choices.sort(Comparator.comparingDouble(choice -> choice.marker().distance()));
    return choices;
  }

  /// The keyboard's way to pick: the markers by their labels.
  QuickPicker<MarkerChoice> markerPicker() {
    var items = markerChoices();
    return new QuickPicker<MarkerChoice>(
        "profileMarker",
        "Search profile markers",
        () -> items,
        choice -> choice.marker().label(),
        MarkerChoice::where,
        MarkerChoice::key,
        choice -> new ListRows.Cell(choice.marker().label(), choice.where()),
        new QuickPicker.Recents(0),
        blank -> blank ? "The profile has no markers to pick." : "No profile marker matches.",
        choice -> {
          pickMarker(choice.source(), choice.marker());
          return true;
        });
  }

  /// Picks a marker: frames its cells and tells the source that supplied it.
  void pickMarker(ProfileData source, ProfileSource.Marker marker) {
    // A list left open can outlive the source, whose cells must then not move the view.
    if (!source.live().getAsBoolean()) return;
    var pick = new ProfileSource.Pick(marker.distance(), Optional.of(marker.id()));
    Runnable tell = () -> source.picked().accept(pick);
    marker.cells().ifPresentOrElse(cells -> frame.accept(cells, tell), tell);
  }

  /// Picks a distance, which every source on the chart hears of.
  void pickDistance(double distance) {
    var pick = new ProfileSource.Pick(distance, Optional.empty());
    for (var data : shown) data.picked().accept(pick);
  }

  /// The drawing, for tests.
  ProfileChart chart() {
    return chart;
  }

  /// Pixels per block along and up, as last painted, for tests.
  double[] paintedScales() {
    var plot = chart.layoutPainted().plot();
    return plot == null ? new double[2] : new double[] {plot.width() / plot.span(), plot.scaleY()};
  }

  /// Whether the empty state shows in place of the chart, for tests.
  boolean showsEmpty() {
    return shown.isEmpty();
  }

  /// A step between ticks that is 1, 2 or 5 times a power of ten and gives about `target` ticks
  /// over `span`.
  static double niceStep(double span, int target) {
    double raw = Math.max(span, 1e-9) / target;
    double power = Math.pow(10, Math.floor(Math.log10(raw)));
    double fraction = raw / power;
    return (fraction <= 1 ? 1 : fraction <= 2 ? 2 : fraction <= 5 ? 5 : 10) * power;
  }
}
