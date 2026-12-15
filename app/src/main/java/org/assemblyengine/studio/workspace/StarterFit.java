package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.StarterExample.GLASS;
import static org.assemblyengine.studio.workspace.StarterExample.POST_TOP_Y;
import static org.assemblyengine.studio.workspace.StarterExample.ROOF_SIZE;
import static org.assemblyengine.studio.workspace.StarterExample.ROOF_Y;
import static org.assemblyengine.studio.workspace.StarterExample.STONE;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.serve.ColumnProbeClient.Answer;
import org.assemblyengine.studio.serve.ColumnProbeClient.Column;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.assemblyengine.studio.serve.ColumnProbeClient.Result;
import org.assemblyengine.studio.serve.ColumnProbeClient.Status;
import org.assemblyengine.studio.settings.SiteState;

/// The example's fixed footprint, with enough space in the dimension for a support, post and roof.
record StarterFit(long x, long z, ServerInfo.Dimension dimension) {
  static final int FIXED_POST_Y = 70;
  private static final int MAX_PROBE_HEIGHT = 512;
  private static final int CHUNK_SIZE = 16;
  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

  static StarterFit in(SiteState.Region region, ServerInfo.Dimension dimension) throws IOException {
    if (region == null || dimension == null || !region.dimension().equals(dimension.id()))
      throw new IOException("Choose a region in the dimension you fetched.");
    long maxY = (long) dimension.minY() + dimension.height() - 1;
    if (dimension.minY() >= POST_TOP_Y || maxY < ROOF_Y)
      throw new IOException(
          "The dimension has no room for both a supported post and a roof at Y 88.");
    if (region.countX() < 1 || region.countZ() < 1)
      throw new IOException("The example needs a region at least one chunk wide.");
    return new StarterFit(
        clamp(14, region.chunkX(), region.countX()),
        clamp(99, region.chunkZ(), region.countZ()),
        dimension);
  }

  private static long clamp(long start, int chunk, int count) {
    long min = (long) chunk * CHUNK_SIZE;
    long end = min + (long) count * CHUNK_SIZE;
    return Math.max(min, Math.min(start, end - ROOF_SIZE));
  }

  Query query(String snapshot, String registry) throws IOException {
    var columns = new ArrayList<Column>();
    long minY = Math.max(dimension.minY(), POST_TOP_Y - (MAX_PROBE_HEIGHT - 1));
    columns.add(new Column(x, z, minY, POST_TOP_Y));
    for (int dx = 0; dx < ROOF_SIZE; dx++) {
      for (int dz = 0; dz < ROOF_SIZE; dz++) {
        columns.add(new Column(x + dx, z + dz, ROOF_Y, ROOF_Y));
      }
    }
    return new Query(fullDigest(snapshot), fullDigest(registry), columns, List.of(STONE, GLASS));
  }

  private static String fullDigest(String digits) throws IOException {
    if (digits == null || !DIGEST.matcher(digits).matches())
      throw new IOException("Studio needs both the fetched world snapshot and block list.");
    return "sha256:" + digits;
  }

  /// The probe has verified the request digests and the order of its answers. The first column is
  /// the post; every remaining column is one cell of the roof.
  StarterExample fit(Result result) throws IOException {
    if (!dimension.id().equals(result.dimension()))
      throw new IOException(
          "The world snapshot is for another dimension. Fetch the intended dimension.");
    if (result.blocks().stream().anyMatch(block -> !block.listed()))
      throw new IOException(
          "The fetched block list is missing stone or glass. Choose available blocks.");
    for (var roof : result.columns().subList(1, result.columns().size())) {
      if (roof.status() != Status.CLEAR) throw roofProblem(roof);
    }
    return new StarterExample(x, z, postBase(result.columns().getFirst()));
  }

  private static IOException roofProblem(Answer roof) {
    var cell = roof.column();
    var spot = " at X %d, Y %d, Z %d.".formatted(cell.x(), ROOF_Y, cell.z());
    return new IOException(
        roof.status() == Status.UNKNOWN
            ? "The world snapshot cannot confirm space for the canopy"
                + spot
                + " Fetch that area again."
            : "The canopy would overlap a block" + spot + " Choose a clear spot for your design.");
  }

  private static long postBase(Answer post) throws IOException {
    var span = post.column();
    var spot = " at X %d, Z %d.".formatted(span.x(), span.z());
    return switch (post.status()) {
      case CLEAR ->
          throw new IOException(
              "There is no support for the post between Y %d and Y %d"
                      .formatted(span.minY(), span.maxY())
                  + spot
                  + " Choose a spot with ground below the canopy.");
      case BLOCKED ->
          throw new IOException(
              "A block in the post's way cannot support it"
                  + spot
                  + " Choose a clear spot above solid ground.");
      case UNKNOWN ->
          throw new IOException(
              "The world snapshot cannot confirm support for the post"
                  + spot
                  + " Fetch that area again.");
      case STURDY -> aboveSupport(post.hit().orElseThrow().y(), spot);
    };
  }

  // A sturdy result also confirms known air above that face, through the top of the post.
  private static long aboveSupport(long support, String spot) throws IOException {
    if (support == POST_TOP_Y)
      throw new IOException(
          "A block fills the last space for the post at Y 87" + spot + " Choose a lower spot.");
    return support + 1;
  }

  boolean hasRoomAtFixedHeight() {
    return dimension.minY() <= FIXED_POST_Y;
  }

  StarterExample fixedHeight() throws IOException {
    if (!hasRoomAtFixedHeight())
      throw new IOException("The dimension has no room for a post starting at Y 70.");
    return new StarterExample(x, z, FIXED_POST_Y);
  }
}
