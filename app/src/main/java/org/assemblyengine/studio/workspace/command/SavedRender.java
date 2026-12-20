package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.RenderInspection.Rendered;

/// A choice in the render note form. The picker worker snapshots cheap file facts and the published
/// image hash. Only the selected images are decoded under the command's site lease.
record SavedRender(String plan, Rendered entry, FileStamp stamp) {
  record FileStamp(Object key, long size, FileTime modified) {
    static Optional<FileStamp> read(Path file) {
      try {
        var attributes =
            Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isRegularFile()) {
          return Optional.of(
              new FileStamp(
                  attributes.fileKey(), attributes.size(), attributes.lastModifiedTime()));
        }
      } catch (IOException | SecurityException gone) {
        return Optional.empty();
      }
      return Optional.empty();
    }
  }

  static List<SavedRender> listed(Path site, String plan) {
    var result = new ArrayList<SavedRender>();
    for (var entry : RenderInspection.inspect(site, plan).entries()) {
      // The engine refuses to note a moved-camera image, so it is not offered as a choice.
      if (entry instanceof Rendered image && image.camera() == null) {
        FileStamp.read(site.resolve(path(plan, image)))
            .ifPresent(stamp -> result.add(new SavedRender(plan, image, stamp)));
      }
    }
    return List.copyOf(result);
  }

  private static String path(String plan, Rendered entry) {
    return ".ae/plans/" + plan + "/renders/" + entry.filename();
  }

  String path() {
    return path(plan, entry);
  }

  /// File size and timestamp can survive an in-place rewrite. Compare the recorded pixels or
  /// content digest too, then require the published index to still describe those exact images.
  static List<SavedRender> changed(Path site, String plan, List<SavedRender> chosen) {
    if (chosen.isEmpty()) return List.of();
    var invalid = chosen.stream().filter(image -> !image.matches(site, plan)).toList();
    if (!invalid.isEmpty()) return invalid;
    var current = new HashSet<>(listed(site, plan));
    return chosen.stream().filter(image -> !current.contains(image)).toList();
  }

  private boolean matches(Path site, String selectedPlan) {
    return plan.equals(selectedPlan)
        && FileStamp.read(site.resolve(path())).filter(stamp::equals).isPresent()
        && RenderImage.read(site, plan, entry).status() == RenderImage.Status.UNVERIFIED;
  }
}
