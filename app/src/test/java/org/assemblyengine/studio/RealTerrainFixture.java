package org.assemblyengine.studio;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.junit.jupiter.api.Assumptions;

/// Terrain tests read saved sites and snapshots from the fixture cache. The captures are inputs to
/// the build. The `prepareRealTerrainAssets` and `prepareRealTerrainTiles` tasks use the pinned
/// Engine to build the asset archive and scene tiles. Tests report missing captures and how to
/// restore them. With `-PrealTerrain=absent` or `AE_REAL_TERRAIN=absent`, the build instead lists
/// the skipped tests at the end of the run.
public final class RealTerrainFixture {
  /// The capture of 100 by 100 chunks: a list of sixteen snapshots, by its digest.
  public static final String REGION_SNAPSHOT =
      "10bcb49543e5848a6de4dacc6c52726c33b0da16d19b366f7d5c5054e6af7595";

  /// The snapshot of 32 by 32 chunks of the smaller site.
  public static final String LOCAL_SNAPSHOT =
      "276b5a7c77beb60d1b92f08633351e97396a09af44647b8a50d713952fa86308";

  private static final Pattern DIGEST = Pattern.compile("\"digest\":\"([0-9a-f]{64})\"");

  private RealTerrainFixture() {}

  /// The folder of the fixture. The build says where it is, since it can be moved with
  /// `-PrealTerrainCache` or `AE_REAL_TERRAIN_CACHE`.
  public static Path root() {
    String moved = System.getProperty("studio.realTerrainCache");
    if (moved != null && !moved.isBlank()) return Path.of(moved);
    return Path.of(
        System.getProperty("user.home"), "Library", "Caches", "AssemblyStudio", "real-terrain-v1");
  }

  public static Path archive() {
    return root().resolve("assets.zip");
  }

  public static Path regionSite() {
    return root().resolve("region-site");
  }

  public static Path localSite() {
    return root().resolve("local-site");
  }

  /// The build converts only the copied inputs. Its tile requests then use this world identity.
  public static void main(String[] arguments) throws IOException {
    var engine = Path.of(arguments[0]);
    var site = Path.of(arguments[1]);
    var world = WorldServeFixture.convert(engine, site);
    System.out.println(WorldServeFixture.scope(engine, world).world().world());
  }

  public static Path regionWorld() {
    return root().resolve("region-site-world");
  }

  public static Path localWorld() {
    return root().resolve("local-site-world");
  }

  public static String instructions() {
    return "Restore the site captures from a fixture backup into "
        + root()
        + ", then run `./gradlew prepareRealTerrainTiles` to build the asset archive and tiles.";
  }

  /// The files of the region's capture that are not under `root`: the site, the list of its
  /// snapshots and each snapshot the list names.
  static List<Path> missingRegionCapture(Path root) {
    var site = root.resolve("region-site");
    var list = site.resolve(".ae/manifests/" + REGION_SNAPSHOT + ".json");
    var needed = new ArrayList<Path>(List.of(site.resolve("site.ae"), list));
    if (Files.isRegularFile(list)) {
      try {
        var digests = DIGEST.matcher(Files.readString(list));
        while (digests.find())
          needed.add(site.resolve(".ae/snapshots/" + digests.group(1) + ".json"));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return needed.stream().filter(file -> !Files.isRegularFile(file)).toList();
  }

  /// The files of the smaller site's capture that are not under `root`.
  static List<Path> missingLocalCapture(Path root) {
    var site = root.resolve("local-site");
    return List.of(
            site.resolve("site.ae"), site.resolve(".ae/snapshots/" + LOCAL_SNAPSHOT + ".json"))
        .stream()
        .filter(file -> !Files.isRegularFile(file))
        .toList();
  }

  /// Fails the test when the region's capture is not all there, or skips it when the build was told
  /// the captures are absent.
  public static void requireRegionCapture() {
    require("region-site", missingRegionCapture(root()));
  }

  /// Fails the test when the smaller site's capture is not all there, or skips it when the build
  /// was told the captures are absent.
  public static void requireLocalCapture() {
    require("local-site", missingLocalCapture(root()));
  }

  private static void require(String site, List<Path> missing) {
    String skips = System.getProperty("studio.realTerrainSkips");
    String test =
        StackWalker.getInstance()
            .walk(frames ->
                frames
                    .map(StackWalker.StackFrame::getClassName)
                    .filter(name -> !name.equals(RealTerrainFixture.class.getName()))
                    .findFirst()
                    .orElse("unknown"));
    require(
        site,
        missing,
        "absent".equals(System.getProperty("studio.realTerrain")),
        test,
        skips == null || skips.isBlank() ? null : Path.of(skips));
  }

  /// Does nothing when no file is missing. Otherwise the test fails, since a gate that passes with
  /// its tests not run says nothing. When the build was told the captures are `absent`, the test is
  /// skipped, and the class and the reason are added to `skips`, which the build reads to list what
  /// was skipped when the run ends.
  static void require(String site, List<Path> missing, boolean absent, String test, Path skips) {
    if (missing.isEmpty()) return;
    if (!absent) throw new AssertionError(failed(site, missing));
    String reason = skipped(site, missing);
    if (skips != null) {
      try {
        Files.createDirectories(skips.getParent());
        Files.writeString(
            skips,
            test + "\t" + reason + "\n",
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    // Gradle's report marks a skipped test and leaves out why, so the reason goes to the test's
    // output as well.
    System.err.println(reason);
    Assumptions.abort(reason);
  }

  private static String files(List<Path> missing) {
    var files = new StringBuilder();
    for (var file : missing) files.append(files.isEmpty() ? "" : ", ").append(file);
    return files.toString();
  }

  /// Why a test failed: what is missing, why the build could not make it, and the two things to do
  /// about it.
  static String failed(String site, List<Path> missing) {
    return "The real terrain fixture's "
        + site
        + " lacks "
        + files(missing)
        + ". These files are a capture of a world, fetched from a server with `ae fetch"
        + " snapshot`, and the build cannot make them. Either copy "
        + site
        + " from a backup of the fixture into "
        + root()
        + " and run `./gradlew prepareRealTerrainTiles`, or, on a machine that cannot have the"
        + " capture, run the tests with `-PrealTerrain=absent` or `AE_REAL_TERRAIN=absent`, which"
        + " skips the tests that draw it and lists them.";
  }

  /// Why a test was skipped, for whoever reads the end of the run.
  static String skipped(String site, List<Path> missing) {
    return "Skipped: the real terrain fixture's "
        + site
        + " lacks "
        + files(missing)
        + ", and the build was told the fixture is absent. To run these tests, copy "
        + site
        + " from a backup of the fixture into "
        + root()
        + ", then run `./gradlew prepareRealTerrainTiles`.";
  }
}
