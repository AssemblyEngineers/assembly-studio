package fixture.test.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.OverlayColumn;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayMark;
import org.assemblyengine.authoring.api.OverlayOutline;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

public final class Tools implements Authoring {
  private static final Name POINTS = new Name("points");
  private static final Name BOX = new Name("box");
  private static final Name ANCHORS = new Name("anchors");
  private static final Name HEIGHT = new Name("height");
  private static final List<Name> KINDS = List.of(new Name("test_piece"));

  @Override
  public void register(AuthoringRegistry registry) {
    // The coded tool exercises every session callback with no domain logic: points in, points
    // out, plus an overlay that each gesture visibly changes.
    registry.tool(
        new ToolDeclaration(
            new Name("reshape"),
            KINDS,
            List.of(new Handle(POINTS, List.of(Axis.X, Axis.Z), 1000)),
            new Reshape(),
            List.of(new Pick(ANCHORS, KINDS, 1, 2)),
            List.of(new ToolRange(HEIGHT))));
    // The Engine supplies this session from the BOX member alone, so it has no code to call.
    registry.tool(
        ToolDeclaration.handles(
            new Name("resize"), KINDS, List.of(new Handle(BOX, List.of(Axis.X, Axis.Z), 1000))));
    registry.solver(new SolverDeclaration(new Name("trace"), KINDS, new Trace()));
    registry.solver(
        new SolverDeclaration(new Name("link"), List.of(new Name("test_link")), new Link()));
  }

  public static final class Reshape implements Tool {
    @Override
    public Session begin(Element element) {
      return new Points(thousandths(element.positions(POINTS)), Optional.of(element.box(BOX)));
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return new Points(List.of(), Optional.empty());
    }
  }

  private static final class Points implements Session {
    private final ArrayList<Point> points;
    private final Optional<Box> frame;
    private List<Name> anchors = List.of();
    private Optional<Height> height = Optional.empty();

    Points(List<Point> points, Optional<Box> frame) {
      this.points = new ArrayList<>(points);
      this.frame = frame;
    }

    @Override
    public State state() {
      var handles = new ArrayList<HandlePoint>();
      for (int i = 0; i < points.size(); i++)
        handles.add(new HandlePoint(POINTS, i, points.get(i), Optional.empty()));
      return new State(handles, commit(), overlay());
    }

    // A guide outline of the box footprint, the points as a proposed line (a guide once anchors
    // are picked), and a warning column at each point over the chosen height.
    private List<OverlayMark> overlay() {
      var marks = new ArrayList<OverlayMark>();
      frame.ifPresent(
          box -> {
            long y = box.min().y();
            marks.add(
                new OverlayOutline(
                    List.of(
                        new Position(box.min().x(), y, box.min().z()),
                        new Position(box.max().x(), y, box.min().z()),
                        new Position(box.max().x(), y, box.max().z()),
                        new Position(box.min().x(), y, box.max().z())),
                    true,
                    OverlayStyle.GUIDE));
          });
      var cells = new ArrayList<Position>();
      for (var point : points)
        cells.add(new Position(cell(point.x()), cell(point.y()), cell(point.z())));
      if (cells.size() >= 2)
        marks.add(
            new OverlayLine(cells, anchors.isEmpty() ? OverlayStyle.PROPOSED : OverlayStyle.GUIDE));
      height.ifPresent(
          range -> {
            for (var cell : cells)
              marks.add(
                  new OverlayColumn(
                      cell.x(), cell.z(), range.from().floor(), range.to().ceil(),
                      OverlayStyle.WARNING));
          });
      return marks;
    }

    @Override
    public State move(Name handle, int index, Point to) {
      check(handle);
      points.set(index, to);
      return state();
    }

    @Override
    public State insert(Name handle, int index, Point point) {
      check(handle);
      points.add(index, point);
      return state();
    }

    @Override
    public State remove(Name handle, int index) {
      check(handle);
      points.remove(index);
      return state();
    }

    @Override
    public State pick(Name pick, List<Name> elements) {
      if (!ANCHORS.equals(pick)) throw new ToolInputRefused();
      anchors = List.copyOf(elements);
      return state();
    }

    // An empty height is refused by the tool itself, so the ordinary input refusal is observable.
    @Override
    public State range(Name range, Rational from, Rational to) {
      if (!HEIGHT.equals(range) || from.equals(to)) throw new ToolInputRefused();
      height = Optional.of(new Height(from, to));
      return state();
    }

    private static void check(Name handle) {
      if (!POINTS.equals(handle)) throw new IllegalArgumentException("unknown handle");
    }

    @Override
    public Proposal commit() {
      return new Proposal(List.of(new Edit(POINTS, text(points))));
    }

    @Override
    public void cancel() {
      points.clear();
    }
  }

  private record Height(Rational from, Rational to) {}

  private static List<Point> thousandths(List<Position> positions) {
    var points = new ArrayList<Point>();
    for (var point : positions)
      points.add(new Point(point.x() * 1000, point.y() * 1000, point.z() * 1000));
    return points;
  }

  private static String text(List<Point> points) {
    var text = new StringBuilder("[");
    for (int i = 0; i < points.size(); i++) {
      if (i > 0) text.append(", ");
      var point = points.get(i);
      text.append('[')
          .append(cell(point.x())).append(", ")
          .append(cell(point.y())).append(", ")
          .append(cell(point.z())).append(']');
    }
    return text.append(']').toString();
  }

  // Round to the nearest whole cell, with an exact half going toward positive infinity.
  private static long cell(long coordinate) {
    long whole = Math.floorDiv(coordinate, 1000);
    return Math.floorMod(coordinate, 1000) >= 500 ? whole + 1 : whole;
  }

  /// Writes what the `test_link` lowerer checks: the link's own digest, then the digest of the
  /// link it follows. A `hold` of n seconds reports progress each second and ends early, stopped,
  /// once the job is cancelled.
  public static final class Link implements Solver {
    private static final Name FROM = new Name("from");
    private static final Name HOLD = new Name("hold");

    @Override
    public Outcome solve(Problem problem, Job job) {
      var element = problem.element();
      long hold = element.has(HOLD) ? element.integer(HOLD) : 0;
      for (long second = 0; second < hold; second++) {
        job.progress(second, hold);
        for (int tick = 0; tick < 100; tick++) {
          if (job.cancelled()) return new Stopped("Link cancelled", List.of());
          try {
            Thread.sleep(10);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Stopped("Link interrupted", List.of());
          }
        }
      }
      var payload = new java.io.ByteArrayOutputStream();
      payload.writeBytes(bytes(element.digest()));
      if (element.has(FROM)) payload.writeBytes(bytes(element.digestOf(FROM)));
      return new Solution(
          new Name("solution"),
          ByteBuffer.wrap(payload.toByteArray()),
          "Linked " + element.name().text(),
          List.of());
    }

    private static byte[] bytes(ByteBuffer buffer) {
      var copy = buffer.duplicate();
      byte[] bytes = new byte[copy.remaining()];
      copy.get(bytes);
      return bytes;
    }
  }

  public static final class Trace implements Solver {
    @Override
    public Outcome solve(Problem problem, Job job) {
      if (job.cancelled()) return new Stopped("Trace cancelled", List.of());
      var element = problem.element();
      var data = (text(thousandths(element.positions(POINTS))) + "\n")
          .getBytes(StandardCharsets.UTF_8);
      return new Solution(
          new Name("solution"),
          ByteBuffer.wrap(data),
          "Traced " + element.positions(POINTS).size() + " points",
          List.of());
    }
  }
}
