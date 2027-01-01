package org.assemblyengine.studio.workspace.preview;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.Overlaps;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.site.SiteScope;

/// Reaches the preview package's package-private seams from tests in other packages, so the seams
/// stay out of the public surface the window uses.
public final class PreviewTestHooks {
  public static final int RUN_LIMIT = SchematicSnapshot.RUN_LIMIT;

  private PreviewTestHooks() {}

  public static SiteScope textureScope(Path root, boolean world) throws IOException {
    root = Files.createDirectories(root).toRealPath();
    if (!world) return SiteScope.legacy(root);
    var file = root.resolve(WorldFormat.FORMAT);
    Files.createDirectories(file.getParent());
    Files.writeString(file, WorldFormat.newDeclaration("hall", "bay"));
    var point = new WorldInspection.Point(0, 0, 0);
    var assembly = new WorldInspection.Assembly("bay", "minecraft:overworld", point, point);
    var inspection =
        new WorldInspection.World(WorldFormat.read(root, "hall", "bay"), assembly, null);
    return new SiteScope(root, inspection);
  }

  /// A schematic snapshot, held for a test that hands it to the preview data.
  public static final class Snapshot {
    private final SchematicSnapshot value;

    private Snapshot(SchematicSnapshot value) {
      this.value = value;
    }

    public String status() {
      return value.status().name();
    }

    public List<Element> elements() {
      return value.elements();
    }

    public Map<String, List<Run>> cells() {
      return value.cells();
    }
  }

  public static Snapshot collect(LanguageServer lsp, List<Element> elements) {
    return new Snapshot(SchematicSnapshot.collect(lsp, elements));
  }

  public static Snapshot complete(List<Element> elements, Map<String, List<Run>> cells) {
    return new Snapshot(new SchematicSnapshot(SchematicSnapshot.Status.COMPLETE, elements, cells));
  }

  public static Snapshot snapshot(PreviewData data) {
    return new Snapshot(data.snapshot());
  }

  public static void useSite(PreviewData data, Snapshot snapshot, Overlaps.Result overlaps) {
    data.useSite(snapshot.value, overlaps);
  }

  public static Overlaps.Result overlaps(PreviewData data) {
    return data.overlaps();
  }

  public static String reason(PreviewData data) {
    return data.reason();
  }

  public static String sourceLabel(PreviewData data) {
    return data.sourceLabel();
  }

  /// The name of the conflict read's result for an element: `SHOWN`, `PENDING` or `NO_OVERLAP`.
  public static String conflictResult(PreviewData data, String element) {
    return data.conflictResult(element).name();
  }

  public static List<Run> conflictRuns(PreviewData data, String element) {
    return data.conflictRuns(element);
  }

  public static boolean conflictReadFailed(PreviewData data) {
    return data.conflictReadFailed();
  }

  public static BooleanSupplier conflictRetry(PreviewData data) {
    return data.conflictRetry();
  }

  public static LocalScene localScene(
      Path site,
      LanguageServer lsp,
      AssetArchiveStore store,
      View3dPane pane,
      SwitchingScene scene,
      LocalScene.Streamers streamers,
      int pauseMillis) {
    return new LocalScene(site, lsp, store, pane, scene, streamers, pauseMillis);
  }

  public static LocalScene.Gate gate(LanguageServer lsp, Optional<Path> archive) {
    return LocalScene.Gate.of(lsp, archive);
  }

  public static boolean drivePending(LocalScene scene) {
    return scene.drivePending();
  }

  public static TileStreamer.PreviewProgress previewProgress(LocalScene scene) {
    return scene.previewProgress();
  }

  public static SceneAssets sceneAssets(
      Path site,
      AssetArchiveStore store,
      GameAssets games,
      Runnable changed,
      BiConsumer<Object, SceneAssets.WriteProblem> writeProblem) {
    return new SceneAssets(SiteScope.legacy(site), store, games, changed, writeProblem::accept);
  }

  public static void checkGameWith(SceneAssets assets, Supplier<SceneAssets.GameCheck> check) {
    assets.checkGameWith(check);
  }

  public static Optional<Path> selected(SceneAssets assets) {
    return assets.selected();
  }
}
