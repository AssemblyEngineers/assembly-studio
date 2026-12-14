package org.assemblyengine.studio.extensions;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;

/// A test extension's Studio module, written only against studio-api, as an extension would be. It
/// reads hand-written structure types from `types.ae` and gives Studio their side on profile and a
/// picture of each, and it supplies its own kit file format. Studio learns nothing about the types
/// or the kit from it except what the contract carries.
public final class SpanTypesModule implements StudioModule {
  /// The element kind and setting this module pictures: a span's structure type.
  public static final String SPAN = "test_span";

  public static final String TYPE = "type";

  static final String TYPES = "types.ae";
  static final int BAYS = 3;

  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private volatile List<SpanType> types = List.of();
  private volatile String shown;
  volatile Throwable failure;
  private StudioContext context;

  @Override
  public void start(StudioContext context) {
    this.context = context;
    context.profile("span", new SpanProfile());
    context.pictures(
        new Contributions.ElementPictures() {
          @Override
          public boolean pictures(String kind, String member) {
            return kind.equals(SPAN) && member.equals(TYPE);
          }

          @Override
          public Optional<Contributions.Picture> picture(String element) {
            return SpanTypesModule.this.picture(element);
          }
        });
    context.kitFormat(new TestKitFormat());
    context.siteFiles().listenDesignChanges(this::reload);
    context
        .selection()
        .listen(selected -> {
          if (!selected.elements().isEmpty()) show(selected.elements().getFirst().id());
        });
    reload();
  }

  /// Draws the named type when it is one of this module's, for tests and the selection.
  void show(String name) {
    if (types.stream().anyMatch(type -> type.name().equals(name))) {
      shown = name;
      signal();
    }
  }

  List<SpanType> types() {
    return types;
  }

  private void reload() {
    var files = context.siteFiles();
    context
        .background()
        .submit(
            () -> SpanType.readAll(files.readDesignText(TYPES)),
            next -> {
              types = next;
              signal();
            },
            failure -> this.failure = failure);
  }

  private void signal() {
    listeners.forEach(Runnable::run);
  }

  private Optional<Contributions.Picture> picture(String element) {
    return types.stream()
        .filter(type -> type.name().equals(element))
        .findFirst()
        .map(SpanType::picture);
  }

  @Override
  public void close() {
    listeners.clear();
  }

  private final class SpanProfile implements ProfileSource {
    @Override
    public List<Line> lines() {
      var current = types;
      if (current.isEmpty()) return List.of();
      var type =
          current.stream()
              .filter(candidate -> candidate.name().equals(shown))
              .findFirst()
              .orElse(current.getFirst());
      return type.profile(BAYS);
    }

    @Override
    public boolean sideOn() {
      return true;
    }

    @Override
    public Registration listen(Runnable changed) {
      listeners.add(changed);
      return () -> listeners.remove(changed);
    }
  }

  /// One hand-written structure type: its span, the width of its supports and its keyed depth below
  /// the deck, read from flat records.
  record SpanType(String name, int span, int supportWidth, List<double[]> keys) {
    private static final Pattern TYPE = Pattern.compile("(?ms)^test_span_type (\\w+) \\{(.*?)^\\}");
    private static final Pattern SPAN = Pattern.compile("max_span = (\\d+)");
    private static final Pattern FOOTPRINT =
        Pattern.compile("min = \\[(-?\\d+),[^\\]]*\\] max = \\[(-?\\d+),");
    private static final Pattern KEY =
        Pattern.compile("\\{ at = ([0-9/]+) below_deck = (\\d+) \\}");
    static final int DECK = 1;
    static final int FOOTING = 4;

    static List<SpanType> readAll(String text) {
      var result = new ArrayList<SpanType>();
      Matcher type = TYPE.matcher(text);
      while (type.find()) {
        var body = type.group(2);
        var span = SPAN.matcher(body);
        var footprint = FOOTPRINT.matcher(body);
        if (!span.find() || !footprint.find()) continue;
        var keys = new ArrayList<double[]>();
        var key = KEY.matcher(body);
        while (key.find())
          keys.add(new double[] {fraction(key.group(1)), Double.parseDouble(key.group(2))});
        result.add(
            new SpanType(
                type.group(1),
                Integer.parseInt(span.group(1)),
                Integer.parseInt(footprint.group(2)) - Integer.parseInt(footprint.group(1)),
                List.copyOf(keys)));
      }
      return List.copyOf(result);
    }

    private static double fraction(String text) {
      int slash = text.indexOf('/');
      return slash < 0
          ? Double.parseDouble(text)
          : Double.parseDouble(text.substring(0, slash))
              / Double.parseDouble(text.substring(slash + 1));
    }

    double below(double at) {
      for (int i = 1; i < keys.size(); i++) {
        var from = keys.get(i - 1);
        var to = keys.get(i);
        if (at <= to[0]) {
          double t = to[0] == from[0] ? 1 : (at - from[0]) / (to[0] - from[0]);
          return from[1] + t * (to[1] - from[1]);
        }
      }
      return keys.getLast()[1];
    }

    double deepest() {
      return keys.stream().mapToDouble(key -> key[1]).max().orElse(0);
    }

    /// The deck's top, with the ground at 0 under the deepest springing.
    double deckTop() {
      return FOOTING + deepest() + DECK;
    }

    /// The underside of one bay starting at `start`, between its two supports.
    List<ProfileSource.Point> underside(double start) {
      var points = new ArrayList<ProfileSource.Point>();
      double from = start + supportWidth;
      double to = start + span;
      for (int i = 0; i <= 16; i++) {
        double at = i / 16.0;
        points.add(new ProfileSource.Point(from + at * (to - from), deckTop() - DECK - below(at)));
      }
      return points;
    }

    ProfileSource.Line support(double start) {
      double top = deckTop() - DECK - below(0);
      return new ProfileSource.Line(
          "Supports",
          List.of(
              new ProfileSource.Point(start, 0),
              new ProfileSource.Point(start, top),
              new ProfileSource.Point(start + supportWidth, top),
              new ProfileSource.Point(start + supportWidth, 0)),
          "cad-role-4");
    }

    /// The first bay's outline, its supports and the bays that repeat it, side on.
    List<ProfileSource.Line> profile(int bays) {
      double length = bays * span + supportWidth;
      var lines = new ArrayList<ProfileSource.Line>();
      lines.add(
          new ProfileSource.Line(
              "Outline",
              List.of(
                  new ProfileSource.Point(0, deckTop()),
                  new ProfileSource.Point(length, deckTop())),
              "accent-text"));
      lines.add(new ProfileSource.Line("Outline", underside(0), "accent-text"));
      for (int bay = 0; bay <= bays; bay++) lines.add(support(bay * span));
      for (int bay = 1; bay < bays; bay++)
        lines.add(new ProfileSource.Line("Repeats", underside(bay * span), "cad-dimension"));
      return List.copyOf(lines);
    }

    /// One bay with its two supports, as a tile picture.
    Contributions.Picture picture() {
      var strokes = new ArrayList<Contributions.Picture.Stroke>();
      double width = span + supportWidth;
      strokes.add(
          new Contributions.Picture.Stroke(
              List.of(
                  new Contributions.Picture.Point(0, deckTop()),
                  new Contributions.Picture.Point(width, deckTop()))));
      strokes.add(
          new Contributions.Picture.Stroke(
              underside(0).stream()
                  .map(point -> new Contributions.Picture.Point(point.distance(), point.height()))
                  .toList()));
      for (double start : new double[] {0, span}) {
        strokes.add(
            new Contributions.Picture.Stroke(
                support(start).points().stream()
                    .map(point -> new Contributions.Picture.Point(point.distance(), point.height()))
                    .toList()));
      }
      return new Contributions.Picture(width, deckTop(), strokes);
    }
  }
}
