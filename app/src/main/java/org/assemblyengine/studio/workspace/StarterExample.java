package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.ViewMode;

/// A small local design for a newly fetched region. It makes no claim about the ground there.
record StarterExample(long x, long z) {
  private static final String POST = "plots/post.ae";
  private static final String CANOPY = "plots/east.ae";

  /// Use the regular workspace restore path so a slow design check cannot move the camera after the
  /// builder has already started looking around.
  SiteState firstView(SiteState state) {
    if (state.view() != null || !state.tabs().open().isEmpty()) return state;
    var direction = Camera.initial();
    var eye =
        Camera.framing(
            new double[] {x, 70, z},
            new double[] {x + 2, 88, z + 2},
            direction.yaw(),
            direction.pitch());
    var camera =
        new SiteState.Camera(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance());
    var selection = new SiteState.Selection(POST, "post", null, -1, null);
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
    var tabs = List.of(new SiteState.OpenTab(POST, 1, 7), new SiteState.OpenTab(CANOPY, 1, 7));
    return state.withView(view).withTabs(new SiteState.Tabs(tabs, POST));
  }

  static String problem(SiteState.Region region, ServerInfo.Dimension dimension) {
    if (region == null || dimension == null) return "Choose a region first.";
    long maxY = (long) dimension.minY() + dimension.height() - 1;
    if (dimension.minY() > 70 || maxY < 88)
      return "The example needs room from Y 70 through Y 88. Open a blank site instead.";
    if (region.countX() < 1 || region.countZ() < 1)
      return "The example needs a region at least one chunk wide.";
    return null;
  }

  static StarterExample create(Path site, SiteState.Region region, ServerInfo.Dimension dimension)
      throws IOException {
    var problem = problem(region, dimension);
    if (problem != null) throw new IOException(problem);
    long minX = (long) region.chunkX() * 16;
    long minZ = (long) region.chunkZ() * 16;
    long maxX = minX + (long) region.countX() * 16 - 1;
    long maxZ = minZ + (long) region.countZ() * 16 - 1;
    long x = Math.max(minX, Math.min(14, maxX - 2));
    long z = Math.max(minZ, Math.min(99, maxZ - 2));
    var root = site.toRealPath();
    var plots = root.resolve("plots");
    if (Files.exists(plots, LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.isDirectory(plots, LinkOption.NOFOLLOW_LINKS))
        throw new IOException("plots is not a site folder.");
    } else Files.createDirectory(plots);
    var post = root.resolve(POST);
    var east = root.resolve(CANOPY);
    if (Files.exists(post, LinkOption.NOFOLLOW_LINKS)
        || Files.exists(east, LinkOption.NOFOLLOW_LINKS))
      throw new IOException(
          "plots/post.ae or plots/east.ae already exists. Open the site to use your files.");
    Files.writeString(
        post,
        box("post", x, 70, z, x, 87, z, "minecraft:stone"),
        StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE);
    try {
      Files.writeString(
          east,
          box("canopy", x, 88, z, x + 2, 88, z + 2, "minecraft:glass"),
          StandardOpenOption.CREATE_NEW,
          StandardOpenOption.WRITE);
    } catch (IOException failure) {
      throw new IOException(
          "Studio created plots/post.ae but could not create plots/east.ae. "
              + "Open the site to review the file.",
          failure);
    }
    return new StarterExample(x, z);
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
