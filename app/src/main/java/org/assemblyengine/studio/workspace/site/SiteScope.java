package org.assemblyengine.studio.workspace.site;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.jspecify.annotations.Nullable;

/// The scope selected before opening the workspace. Disk readers and new connections use this
/// choice even while the service is offline. Only settlement can change on a later inspection.
public record SiteScope(Path root, WorldInspection.@Nullable World inspection) {
  public SiteScope {
    if (inspection != null && !inspection.format().root().equals(root))
      throw new IllegalArgumentException("Inspection belongs to another root: " + root);
  }

  public SiteScope(DemoSite site) {
    this(site.root(), site.world().orElse(null));
  }

  public static SiteScope legacy(Path root) {
    return new SiteScope(root, null);
  }

  public @Nullable WorldFormat world() {
    return inspection == null ? null : inspection.format();
  }

  public boolean sameScope(SiteScope other) {
    return root.equals(other.root)
        && (inspection == null
            ? other.inspection == null
            : other.inspection != null && inspection.sameScope(other.inspection));
  }

  public String label() {
    if (inspection == null) return root.getFileName().toString();
    return inspection.format().world() + " · " + inspection.assembly().name();
  }

  /// Old settings belong to the original site. Keep them available only after undo.
  public Path windowSettings(Path directory) {
    if (inspection == null) return directory;
    return worldSettings(directory, inspection.format().world(), inspection.assembly().name());
  }

  public static Path worldSettings(Path directory, String world, String assembly) {
    return directory.resolve("worlds").resolve(world).resolve(assembly);
  }

  /// A manifest lists every tile in one fetch, which may cover a custom region.
  public String wholeSnapshotLabel() {
    return inspection == null ? "Whole site" : "Full fetch";
  }

  /// The folder whose data the workspace's designs name, relative to the root.
  public Path dataOwner() {
    return inspection == null ? Path.of("") : Path.of(inspection.assembly().name());
  }

  public String store() {
    return inspection == null ? ".ae" : ".ae-world";
  }

  public Path registryDirectory() {
    return root.resolve(store()).resolve("registry");
  }

  public void checkCurrent() throws IOException {
    if (inspection == null) NewerWorld.requireOlderForm(root);
    else inspection.checkCurrent();
  }

  public void connect(LanguageServerSession session, Engine engine) {
    var command = List.of(engine.executable().toString(), "serve");
    if (inspection == null) session.connect(command, root, engine.environment());
    else session.connectWorld(command, root, engine.environment(), inspection, WorldInspect::new);
  }

  public @Nullable String settlementReason(LanguageServerSession session) {
    if (inspection == null) return null;
    return settlementReason(session.world().orElse(inspection));
  }

  public static @Nullable String settlementReason(WorldInspection.World world) {
    var pending = world.pending();
    return pending == null
        ? null
        : "Finish "
            + pending.operation()
            + " at "
            + pending.path()
            + " with "
            + pending.settlement()
            + " first.";
  }
}
