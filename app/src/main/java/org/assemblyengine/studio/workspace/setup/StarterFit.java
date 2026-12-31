package org.assemblyengine.studio.workspace.setup;

import static org.assemblyengine.studio.workspace.setup.StarterExample.GLASS;
import static org.assemblyengine.studio.workspace.setup.StarterExample.ROOF_SIZE;
import static org.assemblyengine.studio.workspace.setup.StarterExample.STONE;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.serve.ColumnProbeClient.Answer;
import org.assemblyengine.studio.serve.ColumnProbeClient.Column;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.assemblyengine.studio.serve.ColumnProbeClient.Result;
import org.assemblyengine.studio.serve.ColumnProbeClient.Status;
import org.assemblyengine.studio.settings.SiteState;
import org.jspecify.annotations.Nullable;

/// Orders the checked footprints independently of the reads. Only the selected candidate supplies
/// coordinates to the design files and initial view.
final class StarterFit {
  private static final int HISTORICAL_ROOF_Y = 88;
  private static final int FIXED_POST_Y = 70;
  private static final int MAX_PROBE_HEIGHT = 512;
  private static final int CHUNK_SIZE = 16;
  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

  private final ServerInfo.Dimension dimension;
  private final Candidate preferred;
  private final List<Candidate> alternatives;

  private StarterFit(
      ServerInfo.Dimension dimension, Candidate preferred, List<Candidate> alternatives) {
    this.dimension = dimension;
    this.preferred = preferred;
    this.alternatives = alternatives;
  }

  static StarterFit in(SiteState.@Nullable Region region, ServerInfo.@Nullable Dimension dimension)
      throws IOException {
    if (region == null || dimension == null || !region.dimension().equals(dimension.id()))
      throw new IOException("Choose a region in the dimension you fetched.");
    if (dimension.height() < 3)
      throw new IOException("The dimension has no room for a support block, post and canopy.");
    if (region.countX() < 1 || region.countZ() < 1)
      throw new IOException("The example needs a region at least one chunk wide.");

    var x = AnchorRange.in(region.chunkX(), region.countX());
    var z = AnchorRange.in(region.chunkZ(), region.countZ());
    long roofY = Math.clamp(HISTORICAL_ROOF_Y, (long) dimension.minY() + 2, maxY(dimension));
    var preferred = new Candidate(x.clamp(14), z.clamp(99), roofY);
    int dx = x.inward(preferred.x());
    int dz = z.inward(preferred.z());
    // Both alternatives clear the original footprint, and share four canopy cells with each
    // other. This keeps their two posts and fourteen distinct roof cells within one Engine read.
    var adjacent = new Candidate(preferred.x() + dx * ROOF_SIZE, preferred.z(), roofY);
    var diagonal = new Candidate(adjacent.x() + dx, adjacent.z() + dz, roofY);
    return new StarterFit(dimension, preferred, List.of(adjacent, diagonal));
  }

  private static long maxY(ServerInfo.Dimension dimension) {
    return (long) dimension.minY() + dimension.height() - 1;
  }

  /// A range of anchors, leaving room for the full canopy on the positive side.
  private record AnchorRange(long min, long max) {
    static AnchorRange in(int chunk, int count) {
      long min = (long) chunk * CHUNK_SIZE;
      return new AnchorRange(min, min + (long) count * CHUNK_SIZE - ROOF_SIZE);
    }

    long clamp(long anchor) {
      return Math.clamp(anchor, min, max);
    }

    // Even one chunk leaves thirteen blocks of travel, so the inward side fits both offsets.
    int inward(long anchor) {
      return anchor - min >= max - anchor ? -1 : 1;
    }
  }

  Query query(@Nullable String snapshot, @Nullable String registry) throws IOException {
    return new Query(
        fullDigest(snapshot),
        fullDigest(registry),
        preferred.columns(dimension.minY()),
        List.of(STONE, GLASS));
  }

  private static String fullDigest(@Nullable String digits) throws IOException {
    if (digits == null || !DIGEST.matcher(digits).matches())
      throw new IOException("Studio needs both the fetched world snapshot and block list.");
    return "sha256:" + digits;
  }

  @FunctionalInterface
  interface AlternativeRead {
    /// The caller rechecks that the wizard still owns the site before starting another read.
    Result read(Query query) throws IOException;
  }

  /// The typed client verifies the identity and order of every answer. Only a confirmed obstruction
  /// in the preferred footprint permits one more read of the same saved inputs.
  StarterExample fit(Query query, Result result, AlternativeRead read) throws IOException {
    return switch (preferred.check(dimension.minY(), answers(result))) {
      case Fits(var example) -> example;
      case Obstructed(var problem) -> tryAlternatives(query, read, problem);
      case Unverified unverified -> throw unverified.refusal();
    };
  }

  private StarterExample tryAlternatives(Query query, AlternativeRead read, String problem)
      throws IOException {
    var columns =
        alternatives.stream()
            .flatMap(candidate -> candidate.columns(dimension.minY()).stream())
            .distinct()
            .toList();
    var retry = new Query(query.snapshot(), query.registry(), columns, query.blockIds());
    var answers = answers(read.read(retry));
    Unverified firstUnverified = null;
    for (var candidate : alternatives) {
      var check = candidate.check(dimension.minY(), answers);
      if (check instanceof Fits fit) return fit.example();
      if (firstUnverified == null && check instanceof Unverified unverified)
        firstUnverified = unverified;
    }
    // The first uncertainty still explains the refusal if neither checked alternative fits.
    if (firstUnverified != null) throw firstUnverified.refusal();
    throw new IOException(
        "Studio couldn’t fit the example in the checked spots. "
            + problem
            + " Open the world to start without an example.");
  }

  private Map<Column, Answer> answers(Result result) throws IOException {
    if (!dimension.id().equals(result.dimension()))
      throw new IOException(
          "The world snapshot is for another dimension. Open the world to check the fetch.");
    if (result.blocks().stream().anyMatch(block -> !block.listed()))
      throw new IOException(
          "The fetched block list is missing stone or glass. Open the world to start without an example.");
    var indexed = new HashMap<Column, Answer>();
    for (var answer : result.columns()) indexed.put(answer.column(), answer);
    return indexed;
  }

  private sealed interface PlacementCheck permits Fits, Obstructed, Unverified {}

  private record Fits(StarterExample example) implements PlacementCheck {}

  private record Obstructed(String problem) implements PlacementCheck {}

  private record Unverified(String problem) implements PlacementCheck {
    IOException refusal() {
      return new IOException(
          "The world snapshot cannot confirm "
              + problem
              + " Open the world to check the fetched area.");
    }
  }

  private record Candidate(long x, long z, long roofY) {
    List<Column> columns(int floor) {
      var columns = new ArrayList<Column>();
      columns.add(postColumn(floor));
      columns.addAll(roofColumns());
      return columns;
    }

    private Column postColumn(int floor) {
      long top = roofY - 1;
      return new Column(x, z, Math.max(floor, top - (MAX_PROBE_HEIGHT - 1)), top);
    }

    private List<Column> roofColumns() {
      var columns = new ArrayList<Column>();
      for (int dx = 0; dx < ROOF_SIZE; dx++) {
        for (int dz = 0; dz < ROOF_SIZE; dz++) {
          columns.add(new Column(x + dx, z + dz, roofY, roofY));
        }
      }
      return columns;
    }

    PlacementCheck check(int floor, Map<Column, Answer> answers) {
      Unverified unverifiedCanopy = null;
      for (var roof : roofColumns()) {
        // The probe client refuses a reply that does not answer every column it asked for.
        var status = Objects.requireNonNull(answers.get(roof)).status();
        if (status == Status.CLEAR) continue;
        var cell = " at X %d, Y %d, Z %d.".formatted(roof.x(), roofY, roof.z());
        if (status != Status.UNKNOWN)
          return new Obstructed("The canopy would overlap a block" + cell);
        if (unverifiedCanopy == null)
          unverifiedCanopy = new Unverified("space for the canopy" + cell);
      }
      // Either part can rule out this footprint even when the other part is unverified.
      var postCheck = post(Objects.requireNonNull(answers.get(postColumn(floor))));
      if (postCheck instanceof Obstructed || unverifiedCanopy == null) return postCheck;
      return unverifiedCanopy;
    }

    private PlacementCheck post(Answer answer) {
      var span = answer.column();
      var spot = " at X %d, Z %d.".formatted(x, z);
      return switch (answer.status()) {
        case CLEAR ->
            new Obstructed(
                "There is no support for the post between Y %d and Y %d"
                        .formatted(span.minY(), span.maxY())
                    + spot);
        case BLOCKED -> new Obstructed("A block in the post’s way cannot support it" + spot);
        case UNKNOWN -> new Unverified("support for the post" + spot);
        case STURDY -> aboveSupport(answer.hit().orElseThrow().y(), spot);
      };
    }

    // A sturdy face also confirms known air above the hit through the top of the interval.
    private PlacementCheck aboveSupport(long support, String spot) {
      if (support == roofY - 1)
        return new Obstructed(
            "A block fills the last space for the post at Y %d".formatted(support) + spot);
      return new Fits(new StarterExample(x, z, support + 1, roofY));
    }
  }

  boolean hasRoomAtFixedHeight() {
    return dimension.minY() <= FIXED_POST_Y && maxY(dimension) >= HISTORICAL_ROOF_Y;
  }

  StarterExample fixedHeight() throws IOException {
    if (!hasRoomAtFixedHeight())
      throw new IOException("The dimension has no room for a post at Y 70 and a canopy at Y 88.");
    return new StarterExample(preferred.x(), preferred.z(), FIXED_POST_Y, HISTORICAL_ROOF_Y);
  }
}
