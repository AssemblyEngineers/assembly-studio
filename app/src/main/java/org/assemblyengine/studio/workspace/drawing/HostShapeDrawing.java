package org.assemblyengine.studio.workspace.drawing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.LevelValidation;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.jspecify.annotations.Nullable;

/// Keeps a draft local to the view until its single whole-member print is confirmed.
public final class HostShapeDrawing implements ShapeDrawing {
  private static final int MAX_DRAWING_POINTS = 4096;
  private static final Pattern CAPITALIZED_WORD = Pattern.compile("^\\p{Lu}\\p{Ll}+(?=\\b)");

  private final ToolPanel tools;
  private final ElementShapes shapes;
  private final ElementInspector inspector;
  private final Supplier<@Nullable String> editRefusal;
  private final LevelReaches reaches;

  /// The extension's range reader for a setting of `element`, or null when none is registered.
  @FunctionalInterface
  public interface LevelReaches {
    ToolSession.@Nullable LevelReach forLevel(
        WorkspaceClient.ElementRef element, String member, int row, @Nullable String field);
  }

  public HostShapeDrawing(
      ToolPanel tools,
      ElementShapes shapes,
      ElementInspector inspector,
      Supplier<@Nullable String> editRefusal,
      LevelReaches reaches) {
    this.tools = tools;
    this.shapes = shapes;
    this.inspector = inspector;
    this.editRefusal = editRefusal;
    this.reaches = reaches;
  }

  private @Nullable String editReason() {
    String reason = editRefusal.get();
    return reason != null ? reason : tools.shapeEditReason();
  }

  /// The selection behind a command that was not refused: no edit passes without a current one.
  private ElementInspector.MemberSelection editable() {
    return Objects.requireNonNull(tools.selection());
  }

  private @Nullable String startReason() {
    String reason = editReason();
    return reason != null ? reason : tools.session().unavailableReason("begin");
  }

  @Override
  public @Nullable String pickReason(@Nullable ShapeId id) {
    var reason = startReason();
    if (reason != null) return reason;
    return shape(id) != null || missingField(id) != null ? null : "Select a shape to redraw.";
  }

  @Override
  public @Nullable String pickLevelReason(@Nullable LevelId id) {
    String reason = startReason();
    if (reason != null) return reason;
    if (id != null && shapes.level(id).isPresent()) return null;
    var candidate = otherLevel();
    return candidate == null
        ? "Select a shape with a level first."
        : "Select " + candidate.article() + " " + candidate.noun() + " first.";
  }

  public record LevelChoice(String label, String noun) {
    String article() {
      return "aeiou".indexOf(noun.charAt(0)) >= 0 ? "an" : "a";
    }
  }

  /// The contextual command is still searchable when its shape is not selected or drawn yet.
  public @Nullable LevelChoice otherLevel() {
    var selected = tools.selection();
    if (selected == null) return null;
    LevelChoice candidate = null;
    for (var member : selected.members().members()) {
      var presentation = inspector.presentation(member);
      var field = levelField(member, presentation);
      if (field == null) continue;
      if (candidate != null) return null;
      candidate =
          new LevelChoice(
              presentation.field(field.name()).label(),
              presentation.singularLabel().toLowerCase(Locale.ROOT));
    }
    return candidate;
  }

  /// Asks about the element whose members the Inspector reported: the element it shows and the one
  /// every print here writes, whether or not the workspace still selects it.
  private ToolSession.@Nullable LevelReach reach(String member, int row, @Nullable String field) {
    var shown = tools.selection();
    return shown == null ? null : reaches.forLevel(shown.members().element(), member, row, field);
  }

  @Override
  public LevelCheck reachableLevels(LevelId id) {
    var reader = reach(id.member(), id.row(), id.field());
    return reader == null
        ? new LevelCheck(false, null)
        : new LevelCheck(true, reader.of(Optional.empty()).orElse(null));
  }

  @Nullable LevelId currentLevel() {
    var candidates = shapes.levelsFor(shapes.current().orElse(null));
    for (var level : candidates) if (level.id().row() >= 0) return level.id();
    return candidates.isEmpty() ? null : candidates.getFirst().id();
  }

  @Override
  public void pickLevel(@Nullable LevelId id) {
    String reason = pickLevelReason(id);
    if (reason != null) {
      tools.session().drawingError(reason);
      return;
    }
    Objects.requireNonNull(id); // only a level that exists passes pickLevelReason
    var level = shapes.level(id).orElseThrow();
    if (id.row() >= 0
        && shapes.current().stream().noneMatch(shape -> shapes.levelsFor(shape).contains(level))) {
      for (var shape : shapes.shapes())
        if (shape.id().row() == id.row() && shape.id().member().equals(id.member())) {
          shapes.select(shape.id(), this);
          break;
        }
    }
    var selected = editable();
    var name =
        id.row() < 0
            ? level.name()
            : MemberNames.address(selected.members(), new ShapeId(id.member(), id.row(), null));
    tools.startDrawing(
        new ToolSession.HostDraft(
            MemberNames.pickLevel(level.name()),
            level.name(),
            true,
            new ToolClient.Sequence(1, 1, false),
            List.of(),
            (points, ignoredLevel, done) -> {
              long y = points.getFirst().y();
              String result = name + " set to " + y + ".";
              if (tools.session().levelPickCheckTimedOut())
                result += " " + LevelValidation.UNCHECKED;
              print(
                  selected,
                  id.address(),
                  "Set",
                  () -> shapes.withLevel(id, level.at(y)),
                  report(done, result));
            },
            null,
            MemberNames.pickLevel(level.name()),
            null,
            reach(id.member(), id.row(), id.field())));
  }

  private ElementShapes.@Nullable Shape shape(@Nullable ShapeId id) {
    for (var shape : shapes.shapes()) if (shape.id().equals(id)) return shape;
    return null;
  }

  private Member.@Nullable Field missingField(@Nullable ShapeId id) {
    if (id == null || id.field() == null || id.row() < 0) return null;
    var member = member(id.member());
    if (member == null
        || !(member.written().map(Member.Written::value).orElse(null)
            instanceof MemberValue.RecordsValue records)
        || id.row() >= records.rows().size()
        || records.rows().get(id.row()).containsKey(id.field())) return null;
    for (var field : member.fields())
      if (field.name().equals(id.field())
          && !field.required()
          && (field.type() == MemberType.BOX || field.type() == MemberType.POSITIONS)) return field;
    return null;
  }

  @Override
  public @Nullable String changeHeightReason(@Nullable ShapeId id) {
    var reason = startReason();
    if (reason != null) return reason;
    var shape = shape(id);
    if (shape == null) return "Select a box to change its height.";
    if (shape.horizontalPath()) return "Only X and Z shape the path.";
    if (shape.kind() != ElementShapes.ShapeKind.BOX) return "Select a box to change its height.";
    return shape.footprint() ? "A footprint has no height to change." : null;
  }

  @Override
  public void changeHeight(@Nullable ShapeId id) {
    String reason = changeHeightReason(id);
    if (reason != null) {
      tools.session().drawingError(reason);
      return;
    }
    Objects.requireNonNull(id); // only a drawn box passes changeHeightReason
    var shape = Objects.requireNonNull(shape(id));
    var box = ((MemberValue.BoxValue) shape.value()).span();
    var selected = editable();
    shapes.select(id, this);
    tools.startHeight(
        new ToolSession.HostDraft(
            "Change height (" + shape.name() + ")",
            "",
            false,
            new ToolClient.Box(),
            List.of(),
            (points, done) ->
                print(
                    selected,
                    id,
                    "Change height for",
                    () -> shapes.withValue(id, boxValue(points)),
                    report(done, shape.name() + " height changed.")),
            null,
            "Update " + shape.name()),
        List.of(box.min(), box.max()));
  }

  @Override
  public @Nullable String addPointReason(@Nullable ShapeId id) {
    var reason = startReason();
    if (reason != null) return reason;
    var shape = shape(id);
    return shape != null && shape.value() instanceof MemberValue.PositionsValue
        ? null
        : "Select a point list first.";
  }

  @Override
  public void addPoint(@Nullable ShapeId id) {
    String reason = addPointReason(id);
    if (reason != null) {
      tools.session().drawingError(reason);
      return;
    }
    Objects.requireNonNull(id); // only a drawn point list passes addPointReason
    var shape = Objects.requireNonNull(shape(id));
    var existing = ((MemberValue.PositionsValue) shape.value()).points();
    int minimum = shape.closed() ? Math.max(1, 3 - existing.size()) : 1;
    shapes.select(id, this);
    start(
        id.member(),
        "Add point to",
        "Add point (" + shape.name() + ")",
        updateLabel(shape),
        "Point list updated for " + shape.name() + ".",
        shape.horizontalPath() ? "" : "Click to add a point at the end.",
        new ToolClient.Sequence(minimum, MAX_DRAWING_POINTS, false),
        existing,
        id,
        shape.horizontalPath() ? new ToolSession.Footprint(null, null) : null,
        (points, level) -> shapes.withValue(id, append(existing, points)));
    tools.layer().appendPoints(shape.closed());
  }

  @Override
  public void redraw(@Nullable ShapeId id) {
    String reason = pickReason(id);
    if (reason != null) {
      tools.session().drawingError(reason);
      return;
    }
    Objects.requireNonNull(id); // only a drawn or missing shape passes pickReason
    var shape = shape(id);
    if (shape == null) {
      addMissingField(id, Objects.requireNonNull(missingField(id)));
      return;
    }
    var ghost =
        switch (shape.value()) {
          case MemberValue.BoxValue box -> List.of(box.span().min(), box.span().max());
          case MemberValue.PositionsValue sequence -> sequence.points();
        };
    shapes.select(id, this);
    boolean box = shape.kind() == ElementShapes.ShapeKind.BOX;
    var level = shapes.levelsFor(id).stream().findFirst().orElse(null);
    String instructions =
        box && level != null && !shape.footprint()
            ? "Use " + MemberNames.pickLevel(level.name()) + " to change the level separately."
            : "";
    start(
        id.member(),
        "Redraw",
        "Redraw (" + shape.name() + ")",
        updateLabel(shape),
        shape.name() + " redrawn.",
        instructions,
        placement(box, shape.closed()),
        ghost,
        id,
        redrawFootprint(shape),
        (points, drawLevel) -> shapes.withValue(id, drawnGeometry(box, points)));
  }

  private static ToolSession.@Nullable Footprint redrawFootprint(ElementShapes.Shape shape) {
    if (shape.horizontalPath()) return new ToolSession.Footprint(null, null);
    return shape.kind() == ElementShapes.ShapeKind.BOX && shape.footprint()
        ? new ToolSession.Footprint(null, Math.round(shape.footprintY()))
        : null;
  }

  private String updateLabel(ElementShapes.Shape shape) {
    String name =
        shape.horizontalPath() ? pathLabel(shape.name(), shape.id().member()) : shape.name();
    return "Update " + name;
  }

  private String pathLabel(String label, String member) {
    var leading = CAPITALIZED_WORD.matcher(label);
    if (!leading.find()) return label;
    String word = leading.group().toLowerCase(Locale.ROOT);
    String memberWord = member.split("_", 2)[0];
    String kindWord = editable().members().element().kind().split("_", 2)[0];
    // Only recase a declaration word. Quote other capitalized labels to keep names as supplied.
    if (word.equals(memberWord)
        || word.equals(MemberNames.singular(memberWord))
        || word.equals(kindWord)) return word + label.substring(leading.end());
    return "“" + label + "”";
  }

  private void addMissingField(ShapeId id, Member.Field field) {
    var presentation = inspector.presentation(Objects.requireNonNull(member(id.member())));
    var fieldPresentation = presentation.field(field.name());
    String row = presentation.rowName(id.row());
    String label = fieldPresentation.label();
    String title = "Add " + label.toLowerCase(Locale.ROOT) + " to " + row;
    boolean box = field.type() == MemberType.BOX;
    start(
        id.member(),
        "Add",
        title,
        title,
        label + " added to " + row + ".",
        "",
        placement(box, false),
        List.of(),
        id,
        box && fieldPresentation.footprint() ? new ToolSession.Footprint(null, null) : null,
        (points, level) -> shapes.withValue(id, drawnGeometry(box, points)));
  }

  @Override
  public @Nullable String addReason(String name) {
    String reason = startReason();
    if (reason != null) return reason;
    var member = member(name);
    if (member != null
        && (member.type() == MemberType.POSITIONS
            || member.type() == MemberType.BOX && member.written().isEmpty()
            || geometryField(member) != null)) return null;
    return "Select a list of shapes or a shape you haven’t drawn yet.";
  }

  private @Nullable Member member(String name) {
    for (var member : editable().members().members()) if (member.name().equals(name)) return member;
    return null;
  }

  private static Member.@Nullable Field geometryField(Member member) {
    if (member.type() == MemberType.RECORDS)
      for (var field : member.fields())
        if (field.type() == MemberType.BOX || field.type() == MemberType.POSITIONS) return field;
    return null;
  }

  @Override
  public void add(String name) {
    String reason = addReason(name);
    if (reason != null) {
      tools.session().drawingError(reason);
      return;
    }
    var member = Objects.requireNonNull(member(name)); // addReason accepts only a member it finds
    var existing = shape(new ShapeId(name, -1, null));
    if (existing != null && existing.horizontalPath()) {
      addPoint(existing.id());
      return;
    }
    var presentation = inspector.presentation(member);
    var field = geometryField(member);
    var addition =
        new Addition(
            member, presentation, field, member.written().map(Member.Written::value).orElse(null));
    String label = presentation.singularLabel();
    var added = addition.address();
    var levelField =
        addition.boxFootprint() && field != null ? levelField(member, presentation) : null;
    var draftFootprint = draftFootprint(addition, added, levelField);
    String addedName = field == null ? label : presentation.rowName(added.row());
    String addLabel =
        "Add "
            + (addition.horizontalPath() ? pathLabel(label, name) : label.toLowerCase(Locale.ROOT));
    start(
        name,
        "Add",
        addLabel,
        addLabel,
        addedName + " added",
        "",
        placement(addition.box(), false),
        List.of(),
        added,
        draftFootprint,
        (points, level) -> addition.withPoints(points, levelField, level));
  }

  private ToolSession.@Nullable Footprint draftFootprint(
      Addition addition, ShapeId added, Member.@Nullable Field levelField) {
    if (addition.horizontalPath()) return new ToolSession.Footprint(null, null);
    if (!addition.boxFootprint()) return null;
    ToolSession.FootprintLevel level = null;
    if (levelField != null) {
      var facts = addition.presentation().level(levelField.name()).orElseThrow();
      level =
          new ToolSession.FootprintLevel(
              facts.label(),
              levelField.type(),
              facts.unwrittenValue().orElse(null),
              reach(added.member(), added.row(), levelField.name()));
    }
    return new ToolSession.Footprint(
        level, null, siblingHeights(addition.member(), addition.geometry()));
  }

  /// The add draft uses the written value at its start to form one whole-member edit on Keep.
  private record Addition(
      Member member,
      MemberPresentation presentation,
      Member.@Nullable Field geometry,
      @Nullable MemberValue existing) {
    ShapeId address() {
      if (geometry == null) return new ShapeId(member.name(), -1, null);
      int row = existing instanceof MemberValue.RecordsValue records ? records.rows().size() : 0;
      return new ShapeId(member.name(), row, geometry.name());
    }

    boolean box() {
      return (geometry == null ? member.type() : geometry.type()) == MemberType.BOX;
    }

    boolean boxFootprint() {
      if (!box()) return false;
      return geometry == null
          ? presentation.footprint()
          : presentation.field(geometry.name()).footprint();
    }

    boolean horizontalPath() {
      return member.type() == MemberType.POSITIONS && presentation.footprint();
    }

    MemberValue withPoints(
        List<Point> points, Member.@Nullable Field levelField, @Nullable MemberValue level) {
      if (geometry != null) {
        var row = presentation.recordDefaults(member);
        row.put(geometry.name(), drawnGeometry(box(), points));
        // A footprint with a level setting is not committed before its level is chosen.
        if (levelField != null) row.put(levelField.name(), Objects.requireNonNull(level));
        var rows = new ArrayList<Map<String, MemberValue>>();
        if (existing instanceof MemberValue.RecordsValue records) rows.addAll(records.rows());
        rows.add(row);
        return new MemberValue.RecordsValue(rows);
      }
      if (existing instanceof MemberValue.PositionsValue sequence) {
        return append(sequence.points(), points);
      }
      return drawnGeometry(box(), points);
    }
  }

  /// Only newly placed points are draft input. The prefix owns its written triples verbatim.
  private static MemberValue.PositionsValue append(List<Point> retained, List<Point> placed) {
    var points = new ArrayList<Point>(retained.size() + placed.size());
    points.addAll(retained);
    points.addAll(placed);
    return new MemberValue.PositionsValue(points);
  }

  /// The Y extent a new footprint box shares with the design's boxes: the rows already in this list
  /// first, then the element's other boxes (a pad lies in the same column as its area). Null when
  /// the design has none yet, so the box spans the site.
  private ToolSession.@Nullable Heights siblingHeights(
      Member member, Member.@Nullable Field field) {
    var ordered = new ArrayList<Member>();
    ordered.add(member);
    for (var other : editable().members().members()) if (other != member) ordered.add(other);
    for (var candidate : ordered) {
      var value = candidate.written().map(Member.Written::value).orElse(null);
      if (value instanceof MemberValue.BoxValue box && candidate != member) return heights(box);
      if (value instanceof MemberValue.RecordsValue records) {
        for (var row : records.rows()) {
          for (var entry : row.entrySet()) {
            if (candidate == member && field != null && !entry.getKey().equals(field.name()))
              continue;
            if (entry.getValue() instanceof MemberValue.BoxValue box) return heights(box);
          }
        }
      }
    }
    return null;
  }

  private static ToolSession.Heights heights(MemberValue.BoxValue box) {
    return new ToolSession.Heights(box.span().min().y(), box.span().max().y());
  }

  private static Member.@Nullable Field levelField(Member member, MemberPresentation presentation) {
    for (var field : member.fields()) {
      if ((field.type() == MemberType.INTEGER || field.type() == MemberType.NUMBER)
          && presentation.level(field.name()).isPresent()) return field;
    }
    return null;
  }

  private static ToolClient.Placement placement(boolean box, boolean closed) {
    return box
        ? new ToolClient.Box()
        : new ToolClient.Sequence(closed ? 3 : 1, MAX_DRAWING_POINTS, closed);
  }

  private void start(
      String member,
      String act,
      String title,
      String finishLabel,
      String result,
      String instructions,
      ToolClient.Placement placement,
      List<Point> ghost,
      ShapeId id,
      ToolSession.@Nullable Footprint draftFootprint,
      BiFunction<List<Point>, @Nullable MemberValue, MemberValue> wholeMember) {
    var selected = editable();
    ToolSession.HeightPrint heightPrint =
        placement instanceof ToolClient.Box && !ghost.isEmpty() && draftFootprint == null
            ? (List<Point> footprint,
                List<Point> points,
                java.util.function.Consumer<@Nullable String> done) ->
                printHeight(selected, id, footprint, points, done)
            : null;
    tools.startDrawing(
        new ToolSession.HostDraft(
            title,
            instructions,
            false,
            placement,
            ghost,
            (List<Point> points,
                @Nullable MemberValue level,
                java.util.function.Consumer<@Nullable String> done) -> {
              print(
                  selected,
                  id == null ? new ShapeId(member, -1, null) : id,
                  act,
                  () -> wholeMember.apply(points, level),
                  reason -> {
                    if (reason == null && id != null && ghost.isEmpty()) inspector.revealShape(id);
                    var levelText = ToolSession.levelText(level);
                    var summary =
                        levelText != null
                            ? result + " at level " + levelText + "."
                            : result.endsWith(".") ? result : result + ".";
                    report(done, summary).accept(reason);
                  });
            },
            heightPrint,
            finishLabel,
            draftFootprint));
  }

  private static MemberValue.Geometry drawnGeometry(boolean box, List<Point> points) {
    return box ? boxValue(points) : new MemberValue.PositionsValue(points);
  }

  private static MemberValue.BoxValue boxValue(List<Point> points) {
    return new MemberValue.BoxValue(new Span(points.getFirst(), points.getLast()));
  }

  private void printHeight(
      ElementInspector.MemberSelection original,
      ShapeId id,
      List<Point> footprint,
      List<Point> points,
      java.util.function.Consumer<@Nullable String> done) {
    var selected = tools.selection();
    if (selected == null
        || !selected.target().path().equals(original.target().path())
        || !selected.members().element().name().equals(original.members().element().name())) {
      String reason =
          "The height wasn’t saved. Select " + original.members().element().name() + " first.";
      tools.session().drawingError(reason, "go.element");
      done.accept(reason);
      return;
    }
    var shape = shape(id);
    if (shape == null || !boxValue(footprint).equals(shape.value())) {
      done.accept("The preview doesn’t match the redrawn box. The height wasn’t saved.");
      return;
    }
    print(
        selected,
        id,
        "Change height for",
        () -> shapes.withValue(id, boxValue(points)),
        report(done, shape.name() + " height changed."));
  }

  private void print(
      ElementInspector.MemberSelection selected,
      ShapeId address,
      String act,
      Supplier<MemberValue> value,
      java.util.function.Consumer<@Nullable String> done) {
    String reason = editReason();
    if (reason == null && !sameDrawingInput(selected, tools.selection()))
      reason =
          "The design changed. The edit to "
              + selected.members().element().name()
              + " wasn’t saved.";
    if (reason != null) {
      done.accept(reason);
      return;
    }
    var draft = tools.session().hostDraft();
    java.util.function.BooleanSupplier current =
        () ->
            tools.session().hostDraft() == draft
                && editReason() == null
                && sameDrawingInput(selected, tools.selection());
    inspector.commit(
        address,
        value.get(),
        act,
        current,
        failure -> {
          done.accept(failure);
          if (failure != null && current.getAsBoolean()) tools.retryShapeEdit(failure, current);
        });
  }

  static boolean sameDrawingInput(
      ElementInspector.MemberSelection original,
      ElementInspector.@Nullable MemberSelection current) {
    // Another check can change compile, findings and solve status without changing this draft's
    // inputs. The snapshot identifies the actual text and its versions, not those observations.
    return current != null
        && original.target().equals(current.target())
        && original.members().retained().snapshot().equals(current.members().retained().snapshot());
  }

  private java.util.function.Consumer<@Nullable String> report(
      java.util.function.Consumer<@Nullable String> done, String result) {
    return reason -> {
      done.accept(reason);
      if (reason == null) tools.drawingResult(result);
    };
  }
}
