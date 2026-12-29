package org.assemblyengine.studio.shapes;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.MemberValue.Geometry;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.jspecify.annotations.Nullable;

/// The editable geometry of one selection, shared by its inspector and drawing. EDT only.
public final class ElementShapes {
  /// The member, zero-based record row if present, and optional field within the row.
  public record ShapeId(String member, int row, @Nullable String field) {}

  public enum ShapeKind {
    BOX,
    POINTS
  }

  /// The written geometry and its presentation. Footprint elevation is kept separate from the
  /// file's coordinates so a display at world height cannot change the next authored edit.
  public record Shape(
      ShapeId id,
      String name,
      int role,
      Geometry value,
      boolean closed,
      boolean footprint,
      double footprintY,
      boolean hasFootprintLevel) {
    public Shape {
      Objects.requireNonNull(value);
    }

    public ShapeKind kind() {
      return switch (value) {
        case MemberValue.BoxValue box -> ShapeKind.BOX;
        case MemberValue.PositionsValue points -> ShapeKind.POINTS;
      };
    }

    /// The footprint uses the written X and Z; its display elevation comes from the world.
    public boolean horizontalPath() {
      return footprint && kind() == ShapeKind.POINTS;
    }
  }

  public record LevelId(String member, int row, @Nullable String field) {
    public ShapeId address() {
      return new ShapeId(member, row, field);
    }
  }

  public record LevelPresentation(String label, Optional<MemberValue> unwrittenValue) {}

  /// Label and effective fallback for a Y coordinate. A null field denotes the member itself.
  @FunctionalInterface
  public interface LevelFields {
    Optional<LevelPresentation> level(@Nullable String field);
  }

  public record Level(LevelId id, String name, MemberType type, Optional<MemberValue> value) {
    public MemberValue at(long y) {
      return type == MemberType.INTEGER
          ? new MemberValue.IntegerValue(y)
          : new MemberValue.NumberValue(Long.toString(y));
    }

    public static double height(MemberValue value) {
      if (value instanceof MemberValue.IntegerValue integer) return integer.value();
      String number = ((MemberValue.NumberValue) value).spelling();
      int slash = number.indexOf('/');
      return slash < 0
          ? Double.parseDouble(number)
          : Double.parseDouble(number.substring(0, slash))
              / Double.parseDouble(number.substring(slash + 1));
    }

    public static MemberValue shifted(MemberValue value, long by) {
      if (by == 0) return value;
      if (value instanceof MemberValue.IntegerValue integer)
        return new MemberValue.IntegerValue(Math.addExact(integer.value(), by));
      String number = ((MemberValue.NumberValue) value).spelling();
      int slash = number.indexOf('/');
      if (slash < 0)
        return new MemberValue.NumberValue(
            new BigDecimal(number).add(BigDecimal.valueOf(by)).toPlainString());
      var denominator = new BigInteger(number.substring(slash + 1));
      var numerator =
          new BigInteger(number.substring(0, slash))
              .add(denominator.multiply(BigInteger.valueOf(by)));
      return new MemberValue.NumberValue(numerator + "/" + denominator);
    }
  }

  public interface Listener {
    void changed(ElementShapes shapes, Object source);
  }

  public enum SelectionOrigin {
    CANVAS
  }

  private final List<Listener> listeners = new CopyOnWriteArrayList<>();
  private final Map<String, Member> members = new LinkedHashMap<>();
  private final Map<LevelId, Level> levels = new LinkedHashMap<>();
  private List<Shape> shapes = List.of();
  private @Nullable ShapeId current;
  private @Nullable Shape selectedShape;
  private @Nullable ShapeId hovered;
  private boolean loaded;

  public List<Shape> shapes() {
    return shapes;
  }

  public Optional<ShapeId> current() {
    return Optional.ofNullable(current);
  }

  public Optional<ShapeId> hovered() {
    return Optional.ofNullable(hovered);
  }

  public void select(@Nullable ShapeId id, Object source) {
    if (Objects.equals(current, id) || id != null && !contains(id)) return;
    selectPart(id);
    changed(source);
  }

  /// Also asks the Inspector to reveal an already-current shape without taking keyboard focus.
  public void selectInCanvas(ShapeId id) {
    if (!contains(id)) return;
    selectPart(id);
    changed(SelectionOrigin.CANVAS);
  }

  private void selectPart(@Nullable ShapeId id) {
    current = id;
    selectedShape = shapeAt(id);
  }

  public void hover(@Nullable ShapeId id, Object source) {
    if (Objects.equals(hovered, id) || (id != null && !contains(id))) return;
    hovered = id;
    changed(source);
  }

  public void clear() {
    members.clear();
    levels.clear();
    loaded = false;
    boolean notify = current != null || !shapes.isEmpty();
    shapes = List.of();
    hovered = current = null;
    selectedShape = null;
    if (!notify) return;
    changed(this);
  }

  public Runnable listen(Listener listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  private void changed(Object source) {
    for (var listener : listeners) listener.changed(this, source);
  }

  public boolean contains(@Nullable ShapeId id) {
    if (id == null) return false;
    var member = members.get(id.member());
    if (member == null) return false;
    if (id.row() < 0) return id.row() == -1 && id.field() == null;
    var value = member.written().map(Member.Written::value).orElse(null);
    if (value instanceof MemberValue.ElementsValue references)
      return id.field() == null && id.row() < references.names().size();
    if (value instanceof MemberValue.PositionsValue positions)
      return id.field() == null && id.row() < positions.points().size();
    if (!(value instanceof MemberValue.RecordsValue records) || id.row() >= records.rows().size())
      return false;
    return id.field() == null
        || member.fields().stream().anyMatch(f -> f.name().equals(id.field()));
  }

  public Optional<Shape> currentShape() {
    return Optional.ofNullable(selectedShape);
  }

  private @Nullable Shape shapeAt(@Nullable ShapeId id) {
    if (id == null) return null;
    var exact = shapeWithId(id);
    if (exact != null) return exact;
    if (id.row() >= 0) return shapeForRow(id);
    if (!isLevel(id)) return null;
    // An element-wide level keeps the current geometry if that geometry survived the rebuild.
    var previous = selectedShape == null ? null : shapeWithId(selectedShape.id());
    return previous != null ? previous : firstShape();
  }

  private @Nullable Shape shapeForRow(ShapeId id) {
    if (id.field() == null) {
      // Individual point rows select their parent sequence.
      var sequence =
          shapes.stream()
              .filter(shape ->
                  shape.kind() == ShapeKind.POINTS
                      && shape.id().row() < 0
                      && shape.id().member().equals(id.member()))
              .findFirst()
              .orElse(null);
      if (sequence != null) return sequence;
    }
    if (id.field() != null && !isLevel(id)) return null;
    return shapes.stream()
        .filter(shape -> shape.id().row() == id.row() && shape.id().member().equals(id.member()))
        .findFirst()
        .orElse(null);
  }

  private boolean isLevel(ShapeId id) {
    return levels.containsKey(new LevelId(id.member(), id.row(), id.field()));
  }

  private @Nullable Shape shapeWithId(ShapeId id) {
    return shapes.stream().filter(shape -> shape.id().equals(id)).findFirst().orElse(null);
  }

  private @Nullable Shape firstShape() {
    return shapes.isEmpty() ? null : shapes.getFirst();
  }

  public Optional<Level> currentLevel() {
    if (current == null) return Optional.empty();
    return level(new LevelId(current.member(), current.row(), current.field()));
  }

  public Optional<Level> level(LevelId id) {
    return Optional.ofNullable(levels.get(id));
  }

  public List<Level> levelsFor(@Nullable ShapeId shape) {
    if (shape == null) return List.of();
    return levels.values().stream()
        .filter(level ->
            level.id().row() < 0
                || level.id().row() == shape.row() && level.id().member().equals(shape.member()))
        .toList();
  }

  public void cycle(int step, Object source) {
    if (shapes.isEmpty()) return;
    int index = currentShape().map(shapes::indexOf).orElse(-1);
    select(shapes.get(Math.floorMod(index + step, shapes.size())).id(), source);
  }

  public static String fallbackName(Member member, boolean singular) {
    String label = MemberNames.label(member.name());
    return singular ? MemberNames.singular(label) : label;
  }

  public void rebuild(WorkspaceClient.Members reply) {
    rebuild(reply, null, null);
  }

  public void rebuild(
      WorkspaceClient.Members reply, @Nullable BiFunction<Member, Boolean, String> names) {
    rebuild(reply, names, null);
  }

  public void rebuild(List<Member> declared, BiFunction<Member, Boolean, String> names) {
    rebuild(declared, names, null);
  }

  public void rebuild(
      WorkspaceClient.Members reply,
      @Nullable BiFunction<Member, Boolean, String> names,
      @Nullable Function<Member, LevelFields> presentation) {
    rebuild(
        reply.members(),
        names == null ? (m, row) -> MemberNames.shape(reply, m, row) : names,
        presentation,
        reply);
  }

  public void rebuild(
      List<Member> declared,
      BiFunction<Member, Boolean, String> names,
      @Nullable Function<Member, LevelFields> presentation) {
    rebuild(declared, names, presentation, null);
  }

  private void rebuild(
      List<Member> declared,
      BiFunction<Member, Boolean, String> names,
      @Nullable Function<Member, LevelFields> presentation,
      WorkspaceClient.@Nullable Members reply) {
    members.clear();
    levels.clear();
    shapes = collectShapes(declared, names, reply);
    if (!shapes.isEmpty() && presentation != null) findLevels(declared, presentation);
    reconcileSelection();
    changed(this);
  }

  private List<Shape> collectShapes(
      List<Member> declared,
      BiFunction<Member, Boolean, String> names,
      WorkspaceClient.@Nullable Members reply) {
    var found = new ArrayList<Shape>();
    int role = 0;
    for (var member : declared) {
      members.put(member.name(), member);
      boolean rows = member.type() == MemberType.RECORDS;
      if (!(rows
          ? member.fields().stream().anyMatch(f -> geometryType(f.type()))
          : geometryType(member.type()))) continue;
      int memberRole = role + 1;
      // An unwritten geometry member still reserves its role so adding it preserves other colors.
      role = memberRole % 6;
      if (member.written().isEmpty()) continue;
      addMemberShapes(
          found,
          member.name(),
          member.written().get().value(),
          names.apply(member, rows),
          memberRole,
          reply);
    }
    return List.copyOf(found);
  }

  private static void addMemberShapes(
      List<Shape> found,
      String member,
      MemberValue value,
      String label,
      int role,
      WorkspaceClient.@Nullable Members reply) {
    if (!(value instanceof MemberValue.RecordsValue records)) {
      add(found, new ShapeId(member, -1, null), value, label, role, reply);
      return;
    }
    for (int row = 0; row < records.rows().size(); row++) {
      String name = label + " " + (row + 1);
      for (var field : records.rows().get(row).entrySet()) {
        add(found, new ShapeId(member, row, field.getKey()), field.getValue(), name, role, reply);
      }
    }
  }

  private void reconcileSelection() {
    if (!loaded) {
      current = firstShapeId();
      loaded = true;
    } else if (current != null && !contains(current)) {
      // Undoing an add can take away the current row. Stay in the same list when it still has
      // another shape, rather than leaving the builder without a current grip.
      current = nearestShapeId(current);
    }
    selectedShape = shapeAt(current);
    if (!contains(hovered)) hovered = null;
  }

  private @Nullable ShapeId firstShapeId() {
    var first = firstShape();
    return first == null ? null : first.id();
  }

  private @Nullable ShapeId nearestShapeId(ShapeId removed) {
    var near =
        shapes.stream()
            .map(Shape::id)
            .filter(id -> id.member().equals(removed.member()))
            .min(Comparator.comparingInt(id -> Math.abs(id.row() - removed.row())))
            .orElse(null);
    return near != null ? near : firstShapeId();
  }

  private void findLevels(List<Member> declared, Function<Member, LevelFields> presentation) {
    for (var member : declared) {
      var fields = presentation.apply(member);
      var value = member.written().map(Member.Written::value).orElse(null);
      if (member.type() == MemberType.RECORDS
          && value instanceof MemberValue.RecordsValue records) {
        if (!members.containsKey(member.name())) continue;
        for (int row = 0; row < records.rows().size(); row++) {
          var values = records.rows().get(row);
          if (values.values().stream().noneMatch(Geometry.class::isInstance)) continue;
          for (var field : member.fields())
            addLevel(
                new LevelId(member.name(), row, field.name()),
                field.type(),
                fields,
                values.get(field.name()));
        }
      } else {
        addLevel(new LevelId(member.name(), -1, null), member.type(), fields, value);
      }
    }
  }

  private void addLevel(
      LevelId id, MemberType type, LevelFields fields, @Nullable MemberValue written) {
    if (type != MemberType.INTEGER && type != MemberType.NUMBER) return;
    var presentation = fields.level(id.field()).orElse(null);
    if (presentation == null) return;
    var effective = Optional.ofNullable(written).or(presentation::unwrittenValue);
    levels.put(id, new Level(id, presentation.label(), type, effective));
  }

  private static boolean geometryType(MemberType type) {
    return type == MemberType.BOX || type == MemberType.POSITIONS;
  }

  private static void add(
      List<Shape> found,
      ShapeId id,
      MemberValue value,
      String name,
      int role,
      WorkspaceClient.@Nullable Members reply) {
    if (!(value instanceof Geometry geometry)) return;
    var facts = facts(reply, id);
    boolean footprint = facts != null && facts.footprint();
    var shape =
        switch (geometry) {
          case MemberValue.BoxValue box -> {
            double y = footprint && reply != null ? footprintLevel(reply, id) : Double.NaN;
            boolean hasLevel = !Double.isNaN(y);
            yield new Shape(
                id,
                name,
                role,
                box,
                false,
                footprint,
                hasLevel ? y : box.span().min().y(),
                hasLevel);
          }
          case MemberValue.PositionsValue points ->
              new Shape(
                  id,
                  name,
                  role,
                  points,
                  closed(reply, facts),
                  id.row() < 0 && footprint,
                  0,
                  false);
        };
    found.add(shape);
  }

  private static boolean closed(
      WorkspaceClient.@Nullable Members reply, WorkspaceClient.@Nullable MemberFacts facts) {
    if (facts == null || reply == null) return false;
    var when = facts.closedWhen().orElse(null);
    if (when == null) return false;
    for (var choice : reply.members()) {
      if (!choice.name().equals(when.member()) || choice.type() != MemberType.CHOICE) continue;
      var presentation = reply.presentation().get(choice.name());
      var value = choice.written().map(Member.Written::value);
      if (presentation != null) value = value.or(presentation::defaultValue);
      return when.matches(value.orElse(null));
    }
    return false;
  }

  private static WorkspaceClient.@Nullable MemberFacts facts(
      WorkspaceClient.@Nullable Members reply, ShapeId id) {
    if (reply == null) return null;
    var facts = reply.presentation().get(id.member());
    return facts != null && id.field() != null ? facts.fields().get(id.field()) : facts;
  }

  private static double footprintLevel(WorkspaceClient.Members reply, ShapeId id) {
    if (id.row() >= 0) {
      var record = reply.presentation().get(id.member());
      if (record != null) {
        for (var member : reply.members()) {
          if (!member.name().equals(id.member())) continue;
          if (!(member.written().orElseThrow().value() instanceof MemberValue.RecordsValue rows))
            break;
          var row = rows.rows().get(id.row());
          for (var field : member.fields()) {
            var value = presentedLevel(record.fields().get(field.name()), row.get(field.name()));
            if (value != null) return Level.height(value);
          }
          break;
        }
      }
    }
    for (var member : reply.members()) {
      var value =
          presentedLevel(
              reply.presentation().get(member.name()),
              member.written().map(Member.Written::value).orElse(null));
      if (value != null) return Level.height(value);
    }
    return Double.NaN;
  }

  private static @Nullable MemberValue presentedLevel(
      WorkspaceClient.@Nullable MemberFacts facts, @Nullable MemberValue written) {
    if (facts == null || facts.coordinate().filter("y"::equals).isEmpty()) return null;
    var value =
        written == null ? facts.inheritedValue().or(facts::defaultValue).orElse(null) : written;
    return value instanceof MemberValue.IntegerValue || value instanceof MemberValue.NumberValue
        ? value
        : null;
  }

  /// Builds the whole member value for a print. The current declaration controls which geometry can
  /// be written, including fields that have no shape yet.
  public MemberValue withValue(ShapeId id, Geometry newValue) {
    var member = members.get(id.member());
    if (member == null) throw new IllegalArgumentException("Unknown shape member");
    if (id.row() == -1 && id.field() == null) return geometry(member.type(), newValue);
    var field =
        member.fields().stream()
            .filter(f -> f.name().equals(id.field()))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown shape field"));
    return replaceField(member, id.row(), field.name(), geometry(field.type(), newValue));
  }

  public MemberValue withLevel(LevelId id, MemberValue replacement) {
    if (!levels.containsKey(id)) throw new IllegalArgumentException("Unknown level");
    if (id.row() < 0) return replacement;
    // A level inside a row was found through its member's fields, so both are here.
    return replaceField(
        Objects.requireNonNull(members.get(id.member())),
        id.row(),
        Objects.requireNonNull(id.field()),
        replacement);
  }

  private static MemberValue replaceField(
      Member member, int row, String name, MemberValue replacement) {
    if (!(member.written().orElseThrow().value() instanceof MemberValue.RecordsValue records)
        || row < 0
        || row >= records.rows().size()) throw new IllegalArgumentException("Unknown shape row");
    var rows = new ArrayList<>(records.rows());
    var previous = rows.get(row);
    var record = new LinkedHashMap<String, MemberValue>();
    // An unwritten optional shape can be picked in an existing row. Insert it in declaration
    // order; never materialise the row's other absent settings.
    for (var field : member.fields()) {
      var value = field.name().equals(name) ? replacement : previous.get(field.name());
      if (value != null) record.put(field.name(), value);
    }
    rows.set(row, record);
    return new MemberValue.RecordsValue(rows);
  }

  private static Geometry geometry(MemberType type, Geometry value) {
    boolean matches =
        switch (type) {
          case BOX -> value instanceof MemberValue.BoxValue;
          case POSITIONS -> value instanceof MemberValue.PositionsValue;
          default -> false;
        };
    if (!matches) throw new IllegalArgumentException("Wrong geometry type for " + type);
    return value;
  }
}
