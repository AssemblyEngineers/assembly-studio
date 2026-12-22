package fixture.test.studio;

import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Contributions;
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

  @Override
  public List<Line> lines() {
    return List.of(
        new Line("Intact ground", List.of(new Point(0, 63), new Point(7, 69), new Point(17, 65))),
        new Line(
            "Target",
            List.of(new Point(0, 63), new Point(7, 66 + invocations % 3), new Point(17, 65))));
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
