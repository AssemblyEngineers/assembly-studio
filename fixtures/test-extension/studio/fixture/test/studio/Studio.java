package fixture.test.studio;

import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// A real Studio module whose contributions exercise the host's per-site registries.
public final class Studio implements StudioModule, ProfileSource {
  private static final Map<Workspace.SolveState, String> SOLVE_LABELS =
      Map.of(
          Workspace.SolveState.ABSENT, "Not solved yet",
          Workspace.SolveState.CURRENT, "Solved",
          Workspace.SolveState.STALE, "Changed since the last solve",
          Workspace.SolveState.INVALID, "The solve result cannot be read. Solve again.");

  private final List<Registration> registrations = new ArrayList<>();
  private final List<Runnable> profileListeners = new ArrayList<>();
  // Where the builder last picked on the profile, which the chart marks.
  private OptionalDouble picked = OptionalDouble.empty();
  private StudioContext context;
  private JPanel pane;
  private JLabel status;
  private JPanel inspector;
  private JLabel activity;
  private JLabel solveStatus;
  private final Viewport.Overlay guide =
      new Viewport.Overlay(
          List.of(
              new Viewport.Line(
                  new Workspace.Point(2, 4, 4),
                  new Workspace.Point(6, 4, 8),
                  "cad-selection",
                  "stroke-selection"),
              new Viewport.Shape(
                  List.of(
                      new Workspace.Point(2, 3, 4),
                      new Workspace.Point(6, 3, 4),
                      new Workspace.Point(6, 3, 8),
                      new Workspace.Point(2, 3, 8)),
                  "earth-cut"),
              new Viewport.ShadedColumn(
                  new Workspace.Point(2, 3, 4), new Workspace.Point(3, 6, 5), "earth-fill")),
          List.of(new Viewport.LegendEntry("Fill", "earth-fill")),
          "Reference");
  private int invocations;

  @Override
  public void start(StudioContext supplied) {
    if (context != null) throw new IllegalStateException("Studio module already started");
    context = supplied;
    pane = new JPanel(new BorderLayout());
    status = new JLabel("Studio module started");
    status.setName("fixture.test.status");
    pane.add(status, BorderLayout.CENTER);
    inspector = new JPanel(new BorderLayout());
    activity = new JLabel("Action invocations: 0");
    activity.setName("fixture.test.activity");
    inspector.add(activity, BorderLayout.CENTER);
    solveStatus = new JLabel();
    solveStatus.setName("fixture.test.solve-status");
    inspector.add(solveStatus, BorderLayout.SOUTH);
    var selected = context.selection();
    showSolveState(selected.current());
    registrations.add(selected.listen(this::showSolveState));
    applyTheme();
    registrations.add(
        context.action(
            new Contributions.Action(
                "greet",
                "Greet from test extension",
                "Show a greeting in the inspector.",
                Optional.of("inspect"),
                Optional.empty(),
                Optional::empty,
                this::greet)));
    registrations.add(
        context.action(
            new Contributions.Action(
                "solve-out-of-date",
                "Solve out of date from test extension",
                "Ask Studio to solve everything that is out of date.",
                Optional.of("solve"),
                Optional.empty(),
                Optional::empty,
                () -> context.jobs().solveOutOfDate())));
    // Not on the toolbar, which the tools' own screenshots show: the palette reaches both.
    registrations.add(
        context.action(survey("survey-box", "Survey a box from test extension", "surveyed.ae")));
    registrations.add(
        context.action(
            survey("survey-selection", "Survey the selection from test extension", "piece.ae")));
    registrations.add(
        context.pane(new Contributions.Pane("status", "Test extension", "right", () -> pane)));
    registrations.add(
        context.toolbar(
            new Contributions.ToolbarGroup(
                "tools", "Test tools", List.of("greet", "solve-out-of-date"))));
    registrations.add(
        context.inspector(
            new Contributions.InspectorSection(
                "details", "Test extension details", () -> inspector)));
    registrations.add(context.overlay("guide", () -> guide));
    var clearance = clearance();
    registrations.add(context.overlay("clearance", () -> clearance));
    registrations.add(context.checkpointStore(".ae/fixture-test"));
    registrations.add(context.profile("terrain-section", this));
    registrations.add(context.tokens().listen(this::applyTheme));
  }

  /// The `copy_style` survey, of a drawn box into a new design file or of the selection into the
  /// piece's.
  private Contributions.Action survey(String id, String label, String path) {
    var area = id.equals("survey-box") ? Jobs.SurveyArea.DRAWN_BOX : Jobs.SurveyArea.SELECTION;
    return new Contributions.Action(
        id,
        label,
        "Propose a kit and a deck that uses it.",
        Optional.of("solve"),
        Optional.empty(),
        Optional::empty,
        () -> {
          var job =
              context
                  .jobs()
                  .startSurvey(
                      new Jobs.SurveyRequest("copy_style", area, Map.of("name", "surveyed"), path));
          registrations.add(job);
          registrations.add(
              job.follow(update -> {
                if (update.state().equals("done")) preview(job);
              }));
        });
  }

  /// Before is the site as it is. Proposed outlines the box the survey read.
  private void preview(Jobs.OwnedJob job) {
    var box = job.surveyedBox().orElseThrow();
    var data = job.proposedData().orElseThrow();
    var min = new Workspace.Point(box.min().x(), box.min().y(), box.min().z());
    var max = new Workspace.Point(box.max().x() + 1, box.max().y() + 1, box.max().z() + 1);
    data.preparePreview(() -> {
      var files = data.files();
      long bytes = 0;
      for (var file : files) bytes += data.read(file, 65_536).length;
      var surveyed =
          new Viewport.Overlay(
              List.of(
                  new Viewport.Outline(
                      min, max, "cad-selection", "stroke-selection", Viewport.LineStyle.DASHED)),
              List.of(new Viewport.LegendEntry("Surveyed", "cad-selection")),
              "Survey");
      return new Jobs.Preview(
          new Viewport.Overlay(List.of(), List.of(), "Survey"),
          surveyed,
          "Adds " + String.join(", ", files) + " (" + bytes + " bytes) and a deck.",
          side -> {});
    });
  }

  /// A dashed clearance line with its height, the box of an opening and a support to pick.
  private Viewport.Overlay clearance() {
    var dimension = "cad-dimension";
    var stroke = "stroke-selection";
    var top = new Workspace.Point(7.5, 5.5, 6.5);
    var support = new Workspace.Point(10, 5, 6);
    var corner = new Workspace.Point(11, 6, 7);
    return new Viewport.Overlay(
        List.of(
            new Viewport.Line(
                new Workspace.Point(1, 5.5, 6.5),
                new Workspace.Point(10, 5.5, 6.5),
                dimension,
                stroke,
                Viewport.LineStyle.DASHED),
            new Viewport.Line(
                new Workspace.Point(7.5, 3, 6.5),
                top,
                dimension,
                stroke,
                Viewport.LineStyle.DASHED),
            new Viewport.Label(top, "2.5 blocks clear", dimension, "ui-caption"),
            new Viewport.Outline(
                new Workspace.Point(2, 4, 5),
                new Workspace.Point(5, 7, 8),
                "cad-protection",
                stroke,
                Viewport.LineStyle.SOLID),
            new Viewport.Pickable(
                List.of(
                    new Viewport.ShadedColumn(support, corner, "cad-snap"),
                    new Viewport.Outline(
                        support, corner, "cad-snap", stroke, Viewport.LineStyle.SOLID)),
                "Show the support",
                this::showSupport)),
        List.of(
            new Viewport.LegendEntry("Clearance", dimension),
            new Viewport.LegendEntry("Opening", "cad-protection"),
            new Viewport.LegendEntry("Support", "cad-snap")),
        "");
  }

  private void showSupport() {
    status.setText("Support picked");
    var target = new Workspace.Point(10.5, 5.5, 6.5);
    context
        .camera()
        .requestMove(new Workspace.CameraPlace(new Workspace.Point(17, 11, 16), target));
  }

  private void showSolveState(Workspace.Selected selected) {
    var state =
        selected.elements().isEmpty()
            ? null
            : selected.elements().getFirst().solved().get("solution");
    solveStatus.setText(state == null ? "" : SOLVE_LABELS.get(state));
    solveStatus.setVisible(state != null);
  }

  private void greet() {
    status.setText("Action invoked " + ++invocations);
    activity.setText("Action invocations: " + invocations);
    for (var listener : List.copyOf(profileListeners)) listener.run();
  }

  // A short bridge along X from (1, 12), inside the site's first chunk: a level deck over a dip,
  // on four supports.
  @Override
  public List<Line> lines() {
    return List.of(new Line("Deck", List.of(new Point(0, 9), new Point(14, 9))));
  }

  @Override
  public List<Band> bands() {
    var surface =
        List.of(
            new Point(0, 6),
            new Point(2, 5),
            new Point(5, 2),
            new Point(9, 1),
            new Point(12, 4),
            new Point(14, 6));
    var floor = List.of(new Point(0, 0), new Point(14, 0));
    return List.of(new Band("Ground", surface, floor, "cad-plan-adopt"));
  }

  @Override
  public List<Marker> markers() {
    return List.of(
        support(1, 2, 5, MarkerState.NORMAL),
        support(2, 5, 2, MarkerState.MOVED),
        support(3, 9, 1, MarkerState.SKIPPED),
        support(4, 12, 4, MarkerState.WARNING));
  }

  private static Marker support(int number, int along, int ground, MarkerState state) {
    var cells = new Jobs.Box(new Jobs.Cell(1 + along, ground, 12), new Jobs.Cell(1 + along, 8, 12));
    return new Marker("p" + number, along, ground, 9, "P" + number, state, Optional.of(cells));
  }

  @Override
  public OptionalDouble selectedAt() {
    return picked;
  }

  @Override
  public void picked(Pick pick) {
    picked = OptionalDouble.of(pick.distance());
    status.setText(
        pick.marker()
            .map(id -> "Picked " + id.toUpperCase(Locale.ROOT))
            .orElse("Picked " + Math.round(pick.distance()) + " blocks along"));
    for (var listener : List.copyOf(profileListeners)) listener.run();
  }

  @Override
  public Registration listen(Runnable changed) {
    profileListeners.add(changed);
    return () -> profileListeners.remove(changed);
  }

  private void applyTheme() {
    var tokens = context.tokens();
    pane.setBackground(tokens.color("surface-panel"));
    status.setForeground(tokens.color("text-primary"));
    status.setFont(tokens.type("ui-body"));
    int padding = tokens.size("space-8");
    pane.setBorder(BorderFactory.createEmptyBorder(padding, padding, padding, padding));
    inspector.setBackground(tokens.color("surface-panel"));
    activity.setForeground(tokens.color("text-secondary"));
    activity.setFont(tokens.type("ui-body"));
    solveStatus.setForeground(tokens.color("text-secondary"));
    solveStatus.setFont(tokens.type("ui-body"));
  }

  @Override
  public void close() {
    if (context == null) return;
    status.setText("Studio module closed");
    status.setEnabled(false);
    try {
      for (int index = registrations.size() - 1; index >= 0; index--)
        registrations.get(index).close();
    } finally {
      registrations.clear();
      try {
        context.close();
      } finally {
        context = null;
      }
    }
  }
}
