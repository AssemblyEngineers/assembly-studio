package org.assemblyengine.studio.workspace.setup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.ViewMode;

/// The geometry and first view of the two design files the wizard can add.
record StarterExample(long x, long z, long postMinY, long roofY) {
  static final int ROOF_SIZE = 3;
  static final String STONE = "minecraft:stone";
  static final String GLASS = "minecraft:glass";

  private static final String POST = "plots/post.ae";
  private static final String CANOPY = "plots/east.ae";

  static String files(String prefix) {
    return prefix + POST + " and " + prefix + CANOPY;
  }

  StarterExample {
    if (postMinY >= roofY)
      throw new IllegalArgumentException("The post must end below the canopy.");
  }

  /// Use the regular workspace restore path so a slow design check cannot move the camera after the
  /// builder has already started looking around.
  SiteState firstView(SiteState state) {
    return firstView(state, "");
  }

  SiteState firstView(SiteState state, String prefix) {
    if (state.view() != null || !state.tabs().open().isEmpty()) return state;
    var direction = Camera.initial();
    var eye =
        Camera.framing(
            new double[] {x, postMinY, z},
            new double[] {x + ROOF_SIZE - 1, roofY, z + ROOF_SIZE - 1},
            direction.yaw(),
            direction.pitch());
    var camera =
        new SiteState.Camera(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance());
    var selection =
        new SiteState.Selection(prefix + POST, prefix.replace('/', '.') + "post", null, -1, null);
    var view =
        new SiteState.View(
            camera,
            SiteState.View.FRAMING_GENERATION,
            ViewMode.SCENE.name(),
            false,
            null,
            null,
            null,
            selection);
    var tabs =
        List.of(
            new SiteState.OpenTab(prefix + POST, 1, 7),
            new SiteState.OpenTab(prefix + CANOPY, 1, 7));
    return state.withView(view).withTabs(new SiteState.Tabs(tabs, prefix + POST));
  }

  String description(String prefix) {
    long height = roofY - postMinY;
    var post =
        "The stone post at X %d, Z %d is %d %s tall, from Y %d through Y %d."
            .formatted(x, z, height, height == 1 ? "block" : "blocks", postMinY, roofY - 1);
    var roof =
        "The %d by %d glass canopy is at Y %d, from X %d to %d and Z %d to %d."
            .formatted(ROOF_SIZE, ROOF_SIZE, roofY, x, x + ROOF_SIZE - 1, z, z + ROOF_SIZE - 1);
    return "Added " + files(prefix) + ". " + post + " " + roof;
  }

  /// Writes the original geometry for preview fixtures that supply a known placement.
  static StarterExample create(Path site, SiteState.Region region, ServerInfo.Dimension dimension)
      throws IOException {
    var example = StarterFit.in(region, dimension).fixedHeight();
    example.write(site.toRealPath());
    return example;
  }

  /// Writes under the real site folder the wizard just checked. CREATE_NEW protects both names if
  /// another writer arrives after the check.
  void write(Path site) throws IOException {
    NewerWorld.requireOlderForm(site);
    writeDesign(site, "");
  }

  void write(World world) throws IOException {
    world.checkCurrent();
    writeDesign(
        world.format().root().resolve(world.assembly().name()), world.assembly().name() + "/");
  }

  private void writeDesign(Path site, String prefix) throws IOException {
    var plots = site.resolve("plots");
    if (Files.exists(plots, LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.isDirectory(plots, LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Choose a different folder for plots.");
    } else Files.createDirectory(plots);
    var post = site.resolve(POST);
    var east = site.resolve(CANOPY);
    if (Files.exists(post, LinkOption.NOFOLLOW_LINKS)
        || Files.exists(east, LinkOption.NOFOLLOW_LINKS))
      throw new IOException(
          prefix
              + POST
              + " or "
              + prefix
              + CANOPY
              + " already exists. Open the world to use your files.");
    Files.writeString(
        post,
        box("post", x, postMinY, z, x, roofY - 1, z, STONE),
        StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE);
    try {
      Files.writeString(
          east,
          box("canopy", x, roofY, z, x + ROOF_SIZE - 1, roofY, z + ROOF_SIZE - 1, GLASS),
          StandardOpenOption.CREATE_NEW,
          StandardOpenOption.WRITE);
    } catch (IOException failure) {
      throw new IOException(
          "Studio created "
              + prefix
              + POST
              + " but could not create "
              + prefix
              + CANOPY
              + ". "
              + "Open the world to review the file.",
          failure);
    }
  }

  private static String box(
      String name, long x, long y, long z, long maxX, long maxY, long maxZ, String block) {
    return "cells "
        + name
        + " {\n  box = { min = ["
        + x
        + ", "
        + y
        + ", "
        + z
        + "] max = ["
        + maxX
        + ", "
        + maxY
        + ", "
        + maxZ
        + "] }\n  block = \""
        + block
        + "\"\n}\n";
  }
}
