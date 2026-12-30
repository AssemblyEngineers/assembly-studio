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
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.RenderInspection.Rendered;
import org.assemblyengine.studio.workspace.site.SiteScope;

/// A choice in the render note form. The picker worker snapshots cheap file facts and the published
/// image hash. Only the selected images are decoded under the command's site lease.
record SavedRender(String plan, Rendered entry, FileStamp stamp, String path, String fingerprint) {
  InspectionRecordInspection.Render reviewed() {
    return new InspectionRecordInspection.Render(path, fingerprint);
  }

  SavedRender(String plan, Rendered entry, FileStamp stamp) {
    this(
        plan,
        entry,
        stamp,
        ".ae/plans/" + plan + "/renders/" + entry.filename(),
        entry.provenance().imageHash());
  }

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
    return listed(SiteScope.legacy(site), plan, ".ae/plans/" + plan + "/renders/");
  }

  static List<SavedRender> listed(SiteScope scope, PlanInspection.Manifest manifest) {
    return listed(
        scope,
        manifest.planId(),
        scope.world() == null
            ? ".ae/plans/" + manifest.planId() + "/renders/"
            : manifest.worldRenderDirectory());
  }

  private static List<SavedRender> listed(SiteScope scope, String plan, String directory) {
    var result = new ArrayList<SavedRender>();
    var world = scope.world();
    var inspection =
        world == null
            ? RenderInspection.inspect(scope.root(), plan)
            : RenderInspection.inspect(world, plan);
    for (var entry : inspection.entries()) {
      // The engine refuses to note a moved-camera image, so it is not offered as a choice.
      if (entry instanceof Rendered image
          && image.camera() == null
          && (world == null || image.view().equals("iso") || image.view().equals("top"))) {
        var path = directory + image.filename();
        var hash = image.provenance().imageHash();
        var fingerprint =
            world != null && !hash.startsWith("sha256:")
                ? InspectionRecordInspection.worldImageFingerprint(world, path)
                : Optional.of(hash);
        FileStamp.read(scope.root().resolve(path))
            .ifPresent(stamp ->
                fingerprint.ifPresent(
                    value -> result.add(new SavedRender(plan, image, stamp, path, value))));
      }
    }
    return List.copyOf(result);
  }

  /// File size and timestamp can survive an in-place rewrite. Compare the recorded pixels or
  /// content digest too, then require the published index to still describe those exact images.
  static List<SavedRender> changed(Path site, String plan, List<SavedRender> chosen) {
    return changed(SiteScope.legacy(site), plan, chosen);
  }

  static List<SavedRender> changed(SiteScope scope, String plan, List<SavedRender> chosen) {
    if (chosen.isEmpty()) return List.of();
    var invalid = chosen.stream().filter(image -> !image.matches(scope, plan)).toList();
    if (!invalid.isEmpty()) return invalid;
    var world = scope.world();
    var manifest = world == null ? null : PlanInspection.inspect(world, plan).manifest();
    if (world != null && manifest == null) return chosen;
    var current =
        new HashSet<>(manifest == null ? listed(scope.root(), plan) : listed(scope, manifest));
    return chosen.stream().filter(image -> !current.contains(image)).toList();
  }

  private boolean matches(SiteScope scope, String selectedPlan) {
    var world = scope.world();
    return plan.equals(selectedPlan)
        && FileStamp.read(scope.root().resolve(path())).filter(stamp::equals).isPresent()
        && (world == null
                    ? RenderImage.read(scope.root(), plan, entry)
                    : RenderImage.read(world, plan, entry))
                .status()
            == RenderImage.Status.UNVERIFIED;
  }
}
