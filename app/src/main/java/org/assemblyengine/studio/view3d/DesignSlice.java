package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.view3d.SliceSource.Plane;
import org.jspecify.annotations.Nullable;

/// A bounded read of compiled cells. The cut travels with the read so a pending compile can retain
/// those cells while independently composing the current finding and outline geometry.
record DesignSlice(
    Cut cut, @Nullable Extent extent, SliceSource.Slice primary, List<CellRun> below) {
  private static final SliceSource.Slice EMPTY = new SliceSource.Slice(List.of(), false);

  record Cut(Mode mode, int at, boolean layerBelow) {
    Plane plane() {
      return mode == Mode.PLAN ? Plane.LAYER : Plane.SECTION;
    }

    boolean contains(Run run) {
      return at == (mode == Mode.PLAN ? run.y() : run.z());
    }

    boolean samePlane(Cut other) {
      return mode == other.mode && at == other.at;
    }
  }

  /// Finding evidence has its own lifetime. A tile arrival can replace compiled cells without
  /// invalidating the bounded evidence the caller asked to show.
  record Conflict(String element, List<Run> runs, Extent extent) {
    static Conflict of(String element, List<Run> runs) {
      var evidence = List.copyOf(runs);
      return new Conflict(element, evidence, bounds(evidence));
    }

    Extent firstLayerExtent() {
      int y = runs.getFirst().y();
      return bounds(runs.stream().filter(run -> run.y() == y).toList());
    }

    private static Extent bounds(List<Run> runs) {
      int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
      int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
      for (var run : runs) {
        minX = Math.min(minX, run.x());
        minY = Math.min(minY, run.y());
        minZ = Math.min(minZ, run.z());
        maxX = Math.max(maxX, run.lastX());
        maxY = Math.max(maxY, run.y());
        maxZ = Math.max(maxZ, run.z());
      }
      return new Extent(minX, minY, minZ, maxX, maxY, maxZ);
    }
  }

  /// The role mask describes this cut's marks before filtering. Layer-below outlines cannot satisfy
  /// current-cut recovery or be picked as cells.
  record Marks(Map<String, List<Run>> runs, int roles, boolean findingHere) {}

  static DesignSlice read(SliceSource source, Cut cut, Extent extent, int limit) {
    return read(source, cut, extent, limit, List.of());
  }

  /// The source's cells never include a cell its element lost to a later one, so the runs the
  /// engine reports as taken are added to the slice here, in the plane the cut looks at.
  static DesignSlice read(
      @Nullable SliceSource source,
      Cut cut,
      @Nullable Extent extent,
      int limit,
      List<CellRun> taken) {
    if (source == null || extent == null) return new DesignSlice(cut, null, EMPTY, List.of());
    var primary =
        withTaken(source.slice(cut.plane(), cut.at(), limit), cut.plane(), cut.at(), taken);
    var below =
        cut.layerBelow() && cut.at() > Integer.MIN_VALUE
            ? withTaken(
                    source.slice(Plane.LAYER, cut.at() - 1, limit),
                    Plane.LAYER,
                    cut.at() - 1,
                    taken)
                .runs()
            : List.<CellRun>of();
    return new DesignSlice(cut, extent, primary, below);
  }

  private static SliceSource.Slice withTaken(
      SliceSource.Slice slice, Plane plane, int at, List<CellRun> taken) {
    var here =
        taken.stream().filter(run -> (plane == Plane.LAYER ? run.y() : run.z()) == at).toList();
    if (here.isEmpty()) return slice;
    var runs = new ArrayList<>(slice.runs());
    runs.addAll(here);
    return new SliceSource.Slice(runs, slice.truncated());
  }

  Marks marks(boolean layerBelow, @Nullable Conflict conflict) {
    var cells = new LinkedHashMap<String, List<Run>>();
    int roles = add(cells, primary.runs(), true);
    if (layerBelow) add(cells, below, false);
    if (conflict == null) return new Marks(cells, roles, false);
    var evidence = conflict.runs().stream().filter(cut::contains).toList();
    if (evidence.isEmpty()) return new Marks(cells, roles, false);
    cells.computeIfAbsent(conflict.element(), name -> new ArrayList<>()).addAll(evidence);
    return new Marks(cells, roles | (1 << Role.CONFLICT.ordinal()), true);
  }

  private static int add(Map<String, List<Run>> cells, List<CellRun> runs, boolean conflicts) {
    int roles = 0;
    for (var run : runs) {
      if (run.kind() == CellRun.Kind.CONFLICT && !conflicts) continue;
      var role = Role.valueOf(run.kind().name());
      roles |= 1 << role.ordinal();
      cells
          .computeIfAbsent(run.owner(), name -> new ArrayList<>())
          .add(new Run(run.y(), run.z(), run.x(), run.length(), role.label(), run.block()));
    }
    return roles;
  }
}
