package org.assemblyengine.studio.demo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneClient.TilesRequest;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.RecordedScene;

/// The world the demo's 3D view shows: terrain the engine's `ae/scene/tiles` built from a snapshot
/// of a real server, recorded under `demo/serve/`, and one synthetic tile with a tall structure.
///
/// The recorded requests are the ones this class makes, so it asks for exactly the regions, details
/// and snapshot the recordings answer. The demo design lies inside the area the tiles cover, and
/// the camera starts on it and the tower north of it.
public final class DemoScene {
  private DemoScene() {}

  /// The cells the demo design plans to set, as the plots of `neotrains-east` give them: `east` and
  /// `yard`. Lowest and highest block of each axis, both included.
  static final Span DESIGN = new Span(new Point(92, 60, -42), new Point(147, 67, -28));

  // The selector of the stored snapshot the tiles were built from, which the replies are keyed on.
  private static final String SNAPSHOT = "fd1ccbebc1d0";

  // The recordings name the optional asset archive relative to the site. The scene textures its
  // quads only when the archive matches the fingerprint named by the tiles.
  private static final String ARCHIVE = "assets.zip";

  /// Where the recordings and the tiles they list are, given the demo site's directory.
  public static Path recordings(Path siteDir) {
    // A demo site is demo/sites/<name>.
    var sites = Objects.requireNonNull(siteDir.toAbsolutePath().normalize().getParent());
    return Objects.requireNonNull(sites.getParent()).resolve("serve");
  }

  /// The tile lists the recordings answer: detail 0 for the tiles the design lies in, detail 1 for
  /// the farther ones south of it, and the one synthetic tile north of it that holds the tower.
  public static List<TilesRequest> requests() {
    return List.of(
        request(0, new Span(new Point(64, 0, -64), new Point(191, 0, -1)), SNAPSHOT),
        request(1, new Span(new Point(64, 0, 0), new Point(191, 0, 63)), SNAPSHOT),
        request(0, TOWER_TILE, TOWER_SNAPSHOT));
  }

  /// The tile north of the design that holds a tower 37 blocks tall, its corridor, and a hill with
  /// a cave mouth. The Engine built it from a synthetic snapshot (`tools/record-tower.py`), so its
  /// meadow does not continue the real terrain beside it.
  static final Span TOWER_TILE = new Span(new Point(128, 0, -128), new Point(191, 0, -65));

  /// The footprint of the tower, the lowest and highest block of each axis, both included. Its
  /// floors are at y 63, 69, 75, 81, 87 and 93, under a roof at y 99.
  public static final Span TOWER = new Span(new Point(140, 63, -92), new Point(156, 100, -76));

  // The stored snapshot the tower tile was built from.
  private static final String TOWER_SNAPSHOT = "a162071b6cd6";

  private static TilesRequest request(int detail, Span region, String snapshot) {
    return new TilesRequest(
        Optional.of(ARCHIVE),
        Optional.empty(),
        detail,
        List.of(SceneTile.Layer.WORLD),
        region,
        Optional.empty(),
        snapshot);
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

  /// A camera that sees the whole design and the tower behind it from the south, with east on the
  /// right and the terrain the tiles hold in front of them.
  ///
  /// A camera framed on the design alone leaves the tower, which stands north-east of it, past the
  /// right edge of a pane narrower than it is tall. The recorded-home fit cannot bring it back,
  /// since it measures only the design's outlines and the tower is terrain. So the target sits
  /// between the design and the tower, and the camera looks a little east of north, which puts the
  /// tower above the platform deck instead of beside it. The distance also takes in the meadow the
  /// tower stands on, the top of its tile, so that the east edge of that block is not cut off. All
  /// of it shows whole as recorded in a pane about three quarters as wide as it is tall. A narrower
  /// pane backs the camera away from the same target, which keeps the design inside.
  public static Camera home() {
    return new Camera(136, 72, -60, YAW, PITCH, 116);
  }

  // From the south and a little west, looking down at a little under half a right angle.
  private static final double YAW = Math.toRadians(190);
  private static final double PITCH = Math.toRadians(40);
}
