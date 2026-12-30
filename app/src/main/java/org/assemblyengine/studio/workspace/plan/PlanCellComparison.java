package org.assemblyengine.studio.workspace.plan;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanCells.Cell;
import org.assemblyengine.studio.artifacts.PlanCells.Kind;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Describes two saved plans using bounded local reads. Call off the event thread.
final class PlanCellComparison {
  private static final int MAX_ROWS = 32;
  private static final Comparator<Point> CELL_ORDER =
      Comparator.comparingLong(Point::y).thenComparingLong(Point::z).thenComparingLong(Point::x);

  private PlanCellComparison() {}

  static String describe(Path site, String from, String to) {
    var problem = pairProblem(from, to);
    if (problem != null) return problem;

    cancelled();
    var left = PlanInspection.inspect(site, from);
    cancelled();
    return describe(site, from, to, left, PlanInspection.inspect(site, to));
  }

  static String describe(
      Path site, String from, String to, PlanInspection.Result left, PlanInspection.Result right) {
    return describe(SiteScope.legacy(site), from, to, left, right);
  }

  static String describe(
      SiteScope scope,
      String from,
      String to,
      PlanInspection.Result left,
      PlanInspection.Result right) {
    var problem = pairProblem(from, to);
    if (problem != null) return problem;
    cancelled();
    var text = new StringBuilder("From ").append(from).append("\nTo ").append(to).append("\n");
    if (!matchesId(from, left) || !matchesId(to, right))
      return text.append("\nStudio couldn’t match the saved cells to the selected plans.")
          .toString();
    if (left.cells().status() != PlanCells.Status.AVAILABLE
        || right.cells().status() != PlanCells.Status.AVAILABLE) {
      text.append("\nStudio couldn’t compare the saved plan cells.\n");
      unavailable(text, "From", left.cells());
      unavailable(text, "To", right.cells());
      return text.toString().stripTrailing();
    }

    text.append("\nCounts are from the two saved plans.\n");
    // Only a result with a manifest lists cells.
    var before = Objects.requireNonNull(left.manifest()).provenance();
    var after = Objects.requireNonNull(right.manifest()).provenance();
    text.append("Engine model ID: ").append(match(before.model(), after.model())).append('\n');
    text.append("World snapshot: ").append(match(before.snapshot(), after.snapshot())).append('\n');
    text.append("Block list: ").append(match(before.registry(), after.registry())).append('\n');
    text.append("Engine build: ")
        .append(match(before.engineBuild(), after.engineBuild()))
        .append('\n');
    boolean align = compatible(scope, from, to, left, right, before, after, text);

    var kinds = new EnumMap<Kind, Counts>(Kind.class);
    var roles = new TreeMap<String, Counts>();
    var elements = new TreeMap<String, Counts>();
    var a = index(left.cells().cells(), false, kinds, roles, elements, align);
    var b = index(right.cells().cells(), true, kinds, roles, elements, align);

    text.append("\nCells by kind\n");
    for (Kind kind : Kind.values()) {
      text.append(kindLabel(kind)).append(": ").append(kinds.getOrDefault(kind, new Counts()));
      text.append('\n');
    }
    rows(text, "Cells by recorded role", roles, false);
    if (!elements.isEmpty())
      text.append("\nAn element’s count includes ownership, co-ownership and conflict entries.");

    if (align) {
      var changes = compare(a, b, elements);
      rows(text, "Cells by element", elements, true);
      text.append(changes);
    } else rows(text, "Cells by element", elements, false);
    return text.toString().stripTrailing();
  }

  private static boolean planId(String id) {
    return id != null && id.matches("p-[0-9a-f]{16}");
  }

  private static @Nullable String pairProblem(String from, String to) {
    if (!planId(from) || !planId(to)) return "Select two saved plans to compare their cells.";
    return from.equals(to) ? "Choose two different saved plans." : null;
  }

  private static boolean matchesId(String id, PlanInspection.Result result) {
    return result.manifest() == null || id.equals(result.manifest().planId());
  }

  private static void unavailable(StringBuilder text, String side, PlanCells.Result cells) {
    if (cells.status() != PlanCells.Status.AVAILABLE)
      text.append(side).append(" plan: ").append(cells.reason()).append('\n');
  }

  private static String match(@Nullable String from, @Nullable String to) {
    if (from == null || to == null) return "unavailable";
    return from.equals(to) ? "same" : "different";
  }

  private static boolean compatible(
      SiteScope scope,
      String from,
      String to,
      PlanInspection.Result left,
      PlanInspection.Result right,
      PlanInspection.Provenance before,
      PlanInspection.Provenance after,
      StringBuilder text) {
    if (!Objects.equals(before.snapshot(), after.snapshot())
        || before.registry() == null
        || !before.registry().equals(after.registry())) {
      text.append(
          "Position comparison requires the same recorded world snapshot and block list.\n");
      return false;
    }

    var world = scope.world();
    var a =
        world == null
            ? dimension(scope.root(), from, before)
            : PlanInspection.dimension(world, from, left.version());
    cancelled();
    var b =
        world == null
            ? dimension(scope.root(), to, after)
            : PlanInspection.dimension(world, to, right.version());
    cancelled();
    if (a == null || b == null) {
      text.append("Studio couldn’t confirm the saved inputs for a position comparison.\n");
      return false;
    }
    if (!a.equals(b)) {
      text.append("Positions are in different dimensions: ")
          .append(a)
          .append(" → ")
          .append(b)
          .append(".\n");
      return false;
    }
    text.append("Dimension: ").append(a).append('\n');
    return true;
  }

  private static @Nullable String dimension(
      Path site, String id, PlanInspection.Provenance inputs) {
    // The inspected cell pair does not carry dimension. Bind the extra manifest read to its
    // content-derived plan ID and recorded snapshot without re-reading either plan's companions.
    Path folder = site.toAbsolutePath().normalize();
    try {
      for (var part : List.of(".ae", "plans", id)) {
        folder = folder.resolve(part);
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return null;
      }
      var file = folder.resolve("manifest.json");
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
      byte[] bytes;
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        bytes = input.readNBytes(PlanInspection.MAX_MANIFEST_BYTES + 1);
      }
      if (bytes.length > PlanInspection.MAX_MANIFEST_BYTES) return null;
      var utf8 = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
      var parsed = Json.parse(utf8.toString());
      if (!(parsed instanceof Map<?, ?>)) return null;
      var manifest = new TreeMap<>(Json.object(parsed));
      if (!id.equals(manifest.remove("plan_id"))
          || !(manifest.remove("info") instanceof Map<?, ?> info)
          || !Objects.equals(inputs.snapshot(), info.get("snapshot"))
          || !(manifest.get("dimension") instanceof String name)) return null;
      var digest =
          MessageDigest.getInstance("SHA-256")
              .digest(Json.encode(sorted(manifest)).getBytes(StandardCharsets.UTF_8));
      return id.equals("p-" + HexFormat.of().formatHex(digest, 0, 8)) ? name : null;
    } catch (IOException
        | IllegalArgumentException
        | ClassCastException
        | SecurityException error) {
      return null;
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }

  // Plan manifest keys are ASCII, so natural ordering gives the contract's code point order.
  private static Object sorted(Object value) {
    if (value instanceof List<?> list)
      return list.stream().map(PlanCellComparison::sorted).toList();
    if (!(value instanceof Map<?, ?> map)) return value;
    var ordered = new TreeMap<String, Object>();
    map.forEach((key, item) -> ordered.put((String) key, sorted(item)));
    return ordered;
  }

  private static Map<Point, Cell> index(
      List<Cell> cells,
      boolean destination,
      Map<Kind, Counts> kinds,
      Map<String, Counts> roles,
      Map<String, Counts> elements,
      boolean align) {
    var positions = new TreeMap<Point, Cell>(CELL_ORDER);
    for (var cell : cells) {
      cancelled();
      kinds.computeIfAbsent(cell.kind(), key -> new Counts()).count(destination);
      String role = cell.owner() == null ? "No recorded role" : cell.owner().role();
      roles.computeIfAbsent(role, key -> new Counts()).count(destination);
      for (var name : elementsOf(cell))
        elements.computeIfAbsent(name, key -> new Counts()).count(destination);
      if (align) positions.put(new Point(cell.x(), cell.y(), cell.z()), cell);
    }
    return positions;
  }

  private static StringBuilder compare(
      Map<Point, Cell> before, Map<Point, Cell> after, Map<String, Counts> elements) {
    var positions = new TreeSet<>(CELL_ORDER);
    positions.addAll(before.keySet());
    positions.addAll(after.keySet());
    int fromOnly = 0;
    int toOnly = 0;
    int changed = 0;
    var fromRows = new StringBuilder();
    var toRows = new StringBuilder();
    var changedRows = new StringBuilder();
    for (var at : positions) {
      cancelled();
      var a = before.get(at);
      var b = after.get(at);
      if (a == null) position(toRows, ++toOnly, at, null, b);
      else if (b == null) position(fromRows, ++fromOnly, at, a, null);
      else if (sameCell(a, b)) continue;
      else position(changedRows, ++changed, at, a, b);

      var oldNames = elementsOf(a);
      var newNames = elementsOf(b);
      for (var name : oldNames) {
        var count = Objects.requireNonNull(elements.get(name)); // index counted every name.
        if (newNames.contains(name)) count.changed++;
        else count.fromOnly++;
      }
      for (var name : newNames)
        if (!oldNames.contains(name)) Objects.requireNonNull(elements.get(name)).toOnly++;
    }

    var text = new StringBuilder("\nRecorded positions\n");
    if (fromOnly + toOnly + changed == 0) return text.append("No saved cell differences.\n");
    group(text, "Only in From", fromOnly, fromRows);
    group(text, "Only in To", toOnly, toRows);
    group(text, "Different in both plans", changed, changedRows);
    return text;
  }

  private static HashSet<String> elementsOf(@Nullable Cell cell) {
    var names = new HashSet<String>();
    if (cell != null) {
      if (cell.owner() != null) names.add(cell.owner().element());
      names.addAll(cell.coOwners());
      names.addAll(cell.contenders());
    }
    return names;
  }

  private static boolean sameCell(Cell a, Cell b) {
    return a.equals(b)
        || a.kind() == b.kind()
            && Objects.equals(a.owner(), b.owner())
            && sameNames(a.coOwners(), b.coOwners())
            && sameNames(a.contenders(), b.contenders())
            && Objects.equals(a.from(), b.from())
            && Objects.equals(a.to(), b.to());
  }

  private static boolean sameNames(List<String> a, List<String> b) {
    return a.equals(b) || a.size() == b.size() && new HashSet<>(a).containsAll(b);
  }

  private static String describe(@Nullable Cell a, @Nullable Cell b) {
    if (a == null) return cellLabel(Objects.requireNonNull(b)); // A position has a side.
    if (b == null) return cellLabel(a);
    var detail = new StringBuilder(cellLabel(a)).append(" → ").append(cellLabel(b));
    if (!Objects.equals(a.from(), b.from())) detail.append(". Recorded starting block differs");
    if (a.to() != null
        && b.to() != null
        && a.to().block().equals(b.to().block())
        && !a.to().equals(b.to())) detail.append(". Destination block properties or data differ");
    if (!Objects.equals(a.owner(), b.owner()) || !sameNames(a.coOwners(), b.coOwners()))
      detail.append(". Ownership differs");
    if (!sameNames(a.contenders(), b.contenders())) detail.append(". Conflicting elements differ");
    return detail.toString();
  }

  private static String cellLabel(Cell cell) {
    var block = cell.to() == null ? cell.from() : cell.to();
    return kindLabel(cell.kind()) + (block == null ? "" : " " + block.block());
  }

  private static String kindLabel(Kind kind) {
    return switch (kind) {
      case WRITE -> "Write";
      case CLEAR -> "Clear";
      case CONFIRM -> "Confirm ownership";
      case CONFLICT -> "Conflict";
    };
  }

  private static void position(
      StringBuilder text, int count, Point at, @Nullable Cell a, @Nullable Cell b) {
    if (count <= MAX_ROWS) {
      text.append("  (")
          .append(at.x())
          .append(", ")
          .append(at.y())
          .append(", ")
          .append(at.z())
          .append(")  ")
          .append(describe(a, b))
          .append('\n');
    }
  }

  private static void group(StringBuilder text, String title, int count, StringBuilder rows) {
    text.append(title).append(": ").append(count).append('\n').append(rows);
    omitted(text, count);
  }

  private static void rows(
      StringBuilder text, String title, Map<String, Counts> rows, boolean positions) {
    text.append("\n").append(title).append('\n');
    if (rows.isEmpty()) text.append("No entries.\n");
    rows.entrySet().stream()
        .limit(MAX_ROWS)
        .forEach(entry -> {
          var counts = entry.getValue();
          text.append(shortName(entry.getKey())).append(": ").append(counts);
          if (positions && counts.fromOnly + counts.toOnly + counts.changed > 0)
            text.append("  (")
                .append(counts.fromOnly)
                .append(" only in From, ")
                .append(counts.toOnly)
                .append(" only in To, ")
                .append(counts.changed)
                .append(" different at the same position)");
          text.append('\n');
        });
    omitted(text, rows.size());
  }

  private static String shortName(String name) {
    return name.length() <= 100
        ? name
        : name.substring(0, 72) + "…" + name.substring(name.length() - 27);
  }

  private static void omitted(StringBuilder text, int count) {
    if (count > MAX_ROWS) text.append("  ").append(count - MAX_ROWS).append(" more entries\n");
  }

  private static void cancelled() {
    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
  }

  private static final class Counts {
    int from;
    int to;
    int fromOnly;
    int toOnly;
    int changed;

    void count(boolean destination) {
      if (destination) to++;
      else from++;
    }

    @Override
    public String toString() {
      int delta = to - from;
      return from + " → " + to + " (" + (delta > 0 ? "+" : "") + delta + ")";
    }
  }
}
