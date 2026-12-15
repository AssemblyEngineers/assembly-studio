package org.assemblyengine.studio.demo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneClient.TilesRequest;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.RecordedScene;

/// The world the demo's 3D view shows: terrain the engine's `ae/scene/tiles` built from a snapshot
/// of a real server, recorded under `demo/serve/`.
///
/// The recorded requests are the ones this class makes, so it asks for exactly the regions, details
/// and snapshot the recordings answer. The demo design lies inside the area the tiles cover, and
/// the camera starts framed on it.
public final class DemoScene {
  private DemoScene() {}

  /// The cells the demo design plans to set, as the plots of `neotrains-east` give them: `east` and
  /// `yard`. Lowest and highest block of each axis, both included.
  static final Span DESIGN = new Span(new Point(92, 60, -42), new Point(147, 67, -28));

  // The selector of the stored snapshot the tiles were built from, which the replies are keyed on.
  private static final String SNAPSHOT = "fd1ccbebc1d0";

  // The path the recordings give the asset archive, relative to the recorded site. The archive is
  // the game's own artwork, so it is not in the repository: a maintainer who has it puts a copy
  // here, and the view textures its quads. The scene checks that it is the archive the tiles name.
  private static final String ARCHIVE = "assets.zip";

  /// Where the recordings and the tiles they list are, given the demo site's directory.
  public static Path recordings(Path siteDir) {
    return siteDir.toAbsolutePath().normalize().getParent().getParent().resolve("serve");
  }

  /// The tile lists the recordings answer: detail 0 for the tiles the design lies in and detail 1
  /// for the farther ones south of it.
  public static List<TilesRequest> requests() {
    return List.of(
        request(0, new Span(new Point(64, 0, -64), new Point(191, 0, -1))),
        request(1, new Span(new Point(64, 0, 0), new Point(191, 0, 63))));
  }

  private static TilesRequest request(int detail, Span region) {
    return new TilesRequest(
        Optional.of(ARCHIVE),
        Optional.empty(),
        detail,
        List.of(SceneTile.Layer.WORLD),
        region,
        Optional.empty(),
        SNAPSHOT);
  }

  /// The scene of the demo site in `siteDir`, loading in the background from its recordings. It is
  /// textured when the archive is in the recorded site directory and is the right one.
  public static RecordedScene open(Path siteDir) {
    return open(new RecordedServe(recordings(siteDir)));
  }

  static RecordedScene open(RecordedServe serve) {
    var archive = serve.siteRoot().resolve(ARCHIVE);
    return open(
        serve, requests(), Files.isRegularFile(archive) ? Optional.of(archive) : Optional.empty());
  }

  static RecordedScene open(
      RecordedServe serve, List<TilesRequest> requests, Optional<Path> archive) {
    return new RecordedScene(new SceneClient(serve), serve.siteRoot(), requests, archive);
  }

  /// A camera that sees the whole design from the south, with east on the right and the terrain the
  /// tiles hold in front of it.
  public static Camera home() {
    return Camera.framing(corner(DESIGN.min()), corner(DESIGN.max()), YAW, PITCH);
  }

  // Looking north from the south and a little east, down at about a third of a right angle.
  private static final double YAW = Math.toRadians(160);
  private static final double PITCH = Math.toRadians(42);

  private static double[] corner(Point point) {
    return new double[] {point.x(), point.y(), point.z()};
  }
}
