package org.assemblyengine.studio.forms;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// The declaration shapes and coordinates of the earthwork used in the design critique.
public final class EarthworkFixture implements MemberPresentation.Provider {
  private static final Member.Field BOX_FIELD =
      new Member.Field("box", MemberType.BOX, true, List.of());

  public final List<Member> members = new ArrayList<>();
  private final Map<String, MemberPresentation> labels = new LinkedHashMap<>();
  private final boolean empty;
  public static final String LONG_SHAPE_NAME = "Landform points along the northern ridge edge";
  public static final String POINTS_HELP =
      "Draw an outline with at least three points for a hill or bowl, or a line with at least two points for a ridge or valley. Only X and Z are used.";
  public static final String KEEP_HELP =
      "Mark buildings, gardens and terrain the work must leave as they are, including all edges where the finished ground must meet the original height.";
  public final String kind;

  public EarthworkFixture(boolean empty) {
    this(empty, false);
  }

  public EarthworkFixture(boolean empty, boolean landform) {
    this.empty = empty;
    kind = landform ? "landform" : "earthwork";
    if (landform) {
      addLandformOutline();
    } else {
      // Member order is declaration order, even when presentation groups span the declaration.
      addWorkAreasAndPads();
      addGradingLimits();
      addTerrainConnections();
    }
  }

  private void addLandformOutline() {
    var outline =
        new MemberValue.PositionsValue(
            List.of(new Point(4, 0, 4), new Point(8, 0, 4), new Point(7, 0, 8)));
    members.add(
        new Member(
            "points",
            MemberType.POSITIONS,
            true,
            List.of(),
            List.of(),
            empty ? Optional.empty() : Optional.of(written(outline))));
    labels.put("points", landformPoints("Points"));
  }

  private static MemberPresentation landformPoints(String label) {
    return new MemberPresentation(
        label,
        Optional.empty(),
        Optional.of(POINTS_HELP),
        Optional.empty(),
        Optional.empty(),
        Optional.of("where"),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        true);
  }

  private void addWorkAreasAndPads() {
    var level = new Member.Field("level", MemberType.INTEGER, true, List.of());
    put(
        "areas",
        MemberType.RECORDS,
        List.of(BOX_FIELD),
        new MemberValue.RecordsValue(List.of(Map.of("box", box(4, -64, 4, 10, -56, 10)))),
        "Mark where ground may change, with room for slopes to meet the unchanged outer edges.",
        "where",
        null,
        null);
    put(
        "pads",
        MemberType.RECORDS,
        List.of(BOX_FIELD, level),
        new MemberValue.RecordsValue(
            List.of(
                Map.of(
                    "box", box(5, -63, 5, 8, -60, 8), "level", new MemberValue.IntegerValue(-60)))),
        "Flat ground at a fixed level.",
        "where",
        null,
        null);
  }

  private void addGradingLimits() {
    put(
        "cut_slope",
        MemberType.NUMBER,
        List.of(),
        new MemberValue.NumberValue("1/3"),
        "Rise for each block of run when cutting.",
        "slopes",
        "blocks per block",
        null);
    put(
        "max_change",
        MemberType.INTEGER,
        List.of(),
        new MemberValue.IntegerValue(6),
        "Limit how far a column can move.",
        "limits",
        "blocks",
        new MemberValue.IntegerValue(2));
    put(
        "fill_slope",
        MemberType.NUMBER,
        List.of(),
        null,
        "Rise for each block of run when filling.",
        "slopes",
        "blocks per block",
        null);
    put(
        "bench_width",
        MemberType.INTEGER,
        List.of(),
        null,
        "Width of each flat step.",
        "slopes",
        "blocks",
        new MemberValue.IntegerValue(2));
    put(
        "bench_every",
        MemberType.INTEGER,
        List.of(),
        null,
        "Height between flat steps.",
        "slopes",
        "blocks",
        null);
  }

  private void addTerrainConnections() {
    addUnset("fits", MemberType.ELEMENTS, "where", "Elements this earthwork must meet.");
    addBoxRecords("keep", KEEP_HELP);
    addBoxRecords("repair", "Areas to restore from the surrounding ground.");
    addBoxRecords("smooth", "Areas of rough ground to smooth.");
    addBoxRecords("terraces", "Areas to turn into flat levels.");
    addUnset("edges", MemberType.ELEMENTS, "where", "Terrace edges to follow.");
    addUnset("shoreline", MemberType.CHOICE, "limits", "Choose whether the water's edge can move.");
    addUnset("replant_from", MemberType.ELEMENT, "planting", "The planting source to use.");
    put(
        "replant_slope",
        MemberType.NUMBER,
        List.of(),
        null,
        "The steepest ground to plant.",
        "planting",
        "blocks per block",
        null);
    put(
        "edge_smooth",
        MemberType.INTEGER,
        List.of(),
        null,
        "Distance to blend into the surrounding ground.",
        "limits",
        "blocks",
        null);
  }

  private void addBoxRecords(String name, String description) {
    put(name, MemberType.RECORDS, List.of(BOX_FIELD), null, description, "where", null, null);
  }

  private void addUnset(String name, MemberType type, String group, String description) {
    put(name, type, List.of(), null, description, group, null, null);
  }

  public static MemberValue.BoxValue box(long x, long y, long z, long x1, long y1, long z1) {
    return new MemberValue.BoxValue(new Span(new Point(x, y, z), new Point(x1, y1, z1)));
  }

  public static Member.Written written(MemberValue value) {
    var pos = new WorkspaceEdit.Position(0, 0);
    return new Member.Written(value, new WorkspaceEdit.Range(pos, pos));
  }

  private void put(
      String name,
      MemberType type,
      List<Member.Field> fields,
      MemberValue value,
      String desc,
      String group,
      String unit,
      MemberValue def) {
    var words = type == MemberType.CHOICE ? List.of("hold", "change") : List.<String>of();
    var m =
        new Member(
            name,
            type,
            false,
            words,
            fields,
            empty ? Optional.empty() : Optional.ofNullable(value).map(EarthworkFixture::written));
    members.add(m);
    var choices =
        words.isEmpty()
            ? List.<MemberPresentation.Choice>of()
            : List.of(
                new MemberPresentation.Choice(
                    "hold", "Keep shoreline", Optional.of("Keep the existing water's edge.")),
                new MemberPresentation.Choice(
                    "change", "Move shoreline", Optional.of("Allow the water's edge to move.")));
    var fp =
        new MemberPresentation(
            "Pad level",
            Optional.empty(),
            Optional.of("Elevation of the finished pad."),
            Optional.of("blocks"),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            List.of(),
            Map.of(),
            Optional.of("y"),
            Optional.empty(),
            Optional.empty());
    labels.put(
        name,
        new MemberPresentation(
            switch (name) {
              case "areas" -> "Work areas";
              case "pads" -> "Flat pads";
              default -> MemberPresentation.fallback(m).label();
            },
            switch (name) {
              case "areas" -> Optional.of("Area");
              case "pads" -> Optional.of("Pad");
              case "fits" -> Optional.of("Landform");
              default -> Optional.empty();
            },
            Optional.of(desc),
            Optional.ofNullable(unit),
            Optional.ofNullable(def),
            Optional.of(group),
            def == null ? Optional.empty() : Optional.of(new MemberValue.IntegerValue(0)),
            def == null ? Optional.empty() : Optional.of(new MemberValue.IntegerValue(20)),
            choices,
            name.equals("pads") ? Map.of("level", fp) : Map.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty()));
  }

  public void longPointName() {
    labels.put("points", landformPoints(LONG_SHAPE_NAME));
  }

  public void padFootprint() {
    var pads = labels.get("pads");
    var none = Optional.<String>empty();
    var box =
        new MemberPresentation(
            "Footprint",
            none,
            none,
            none,
            Optional.empty(),
            none,
            Optional.empty(),
            Optional.empty(),
            List.of(),
            Map.of(),
            none,
            none,
            Optional.empty(),
            Optional.empty(),
            true);
    labels.put(
        "pads",
        new MemberPresentation(
            pads.label(),
            pads.singular(),
            pads.description(),
            pads.unit(),
            pads.defaultValue(),
            pads.group(),
            pads.minimum(),
            pads.maximum(),
            pads.choices(),
            Map.of("level", pads.field("level"), "box", box),
            pads.coordinate(),
            pads.inherits(),
            pads.inheritedValue(),
            pads.appliesWhen(),
            pads.footprint()));
  }

  public void inheritBenchInterval(int blocks) {
    inherit("bench_every", "Bench interval", new MemberValue.IntegerValue(blocks));
  }

  public void inheritCutSlope() {
    inherit("cut_slope", "Cut slope", new MemberValue.NumberValue("1/4"));
  }

  public void inspectorDensity() {
    inherit("fill_slope", "Fill slope", new MemberValue.NumberValue("1/3"));
    inheritBenchInterval(0);
    inherit("bench_width", "Bench width", new MemberValue.IntegerValue(3));
    addPlantingChoice("vegetation_to_clear", null);
    inherit("vegetation_to_clear", "Vegetation to clear", new MemberValue.TextValue("changed"));
    addPlantingChoice("replanting", new MemberValue.TextValue("none"));
  }

  public void fitLandform(String name) {
    int index = 0;
    while (!members.get(index).name().equals("fits")) index++;
    var member = members.get(index);
    members.set(
        index,
        new Member(
            member.name(),
            member.type(),
            member.required(),
            member.words(),
            member.fields(),
            Optional.of(written(new MemberValue.ElementsValue(List.of(name))))));
  }

  private void addPlantingChoice(String name, MemberValue value) {
    var choices =
        name.equals("vegetation_to_clear")
            ? List.of(
                new MemberPresentation.Choice(
                    "changed",
                    "Changed",
                    Optional.of("Remove vegetation that would obstruct the work.")),
                new MemberPresentation.Choice(
                    "all",
                    "All",
                    Optional.of(
                        "Also clear vegetation from unchanged ground where it can be removed safely.")))
            : List.of(
                new MemberPresentation.Choice(
                    "match",
                    "Match sampled vegetation",
                    Optional.of(
                        "Plant gentle changed ground to match the mix and density of sampled vegetation.")),
                new MemberPresentation.Choice(
                    "none",
                    "Do not replant",
                    Optional.of("Do not add new vegetation after grading.")));
    members.add(
        new Member(
            name,
            MemberType.CHOICE,
            false,
            choices.stream().map(MemberPresentation.Choice::word).toList(),
            List.of(),
            Optional.ofNullable(value).map(EarthworkFixture::written)));
    labels.put(
        name,
        new MemberPresentation(
            MemberPresentation.fallback(name).label(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.of("planting"),
            Optional.empty(),
            Optional.empty(),
            choices,
            Map.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty()));
  }

  private void inherit(String name, String label, MemberValue siteValue) {
    var current = labels.get(name);
    labels.put(
        name,
        new MemberPresentation(
            label,
            current.singular(),
            current.description(),
            current.unit(),
            current.defaultValue(),
            current.group(),
            current.minimum(),
            current.maximum(),
            current.choices(),
            current.fields(),
            current.coordinate(),
            Optional.of(name),
            Optional.of(siteValue)));
  }

  @Override
  public MemberPresentation member(Member m) {
    return labels.get(m.name());
  }

  @Override
  public List<MemberPresentation.Group> groups() {
    return List.of(
        new MemberPresentation.Group("where", "Where"),
        new MemberPresentation.Group("limits", "Shape limits"),
        new MemberPresentation.Group("slopes", "Slopes and benches"),
        new MemberPresentation.Group("planting", "Planting"));
  }

  public Object reply() {
    var entries = new ArrayList<Map<String, Object>>();
    for (var m : members) {
      var entry = new LinkedHashMap<String, Object>();
      entry.put("name", m.name());
      entry.put("type", m.type().name());
      entry.put("presence", m.required() ? "required" : "optional");
      entry.put("value", null);
      entry.put("range", null);
      entry.put("words", m.words().isEmpty() ? null : m.words());
      entry.put(
          "fields",
          m.fields().isEmpty()
              ? null
              : m.fields().stream()
                  .map(f -> {
                    var field = new LinkedHashMap<String, Object>();
                    field.put("name", f.name());
                    field.put("type", f.type().name());
                    field.put("words", null);
                    labels
                        .get(m.name())
                        .field(f.name())
                        .coordinate()
                        .ifPresent(coordinate -> field.put("coordinate", coordinate));
                    return field;
                  })
                  .toList());
      m.written()
          .ifPresent(w -> {
            entry.put("value", w.value().toJson());
            entry.put(
                "range",
                Map.of(
                    "start",
                    Map.of("line", 0L, "character", 0L),
                    "end",
                    Map.of("line", 0L, "character", 1L)));
          });
      entries.add(entry);
    }
    return Map.of(
        "element",
        Map.of("name", "east_hill", "component", "earthworks", "kind", kind),
        "members",
        entries,
        "snapshot",
        "0".repeat(64),
        "versions",
        Map.of("grade.ae", 1L),
        "compile",
        1L,
        "stale",
        false);
  }
}
