package org.assemblyengine.studio.demo;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneClient.TilesRequest;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.RecordedScene;
import org.assemblyengine.studio.view3d.SliceSource.Extent;

/// The presentation of a recorded site. A sample opens at a declaration in its design and uses the
/// tiles recorded for it. The diagnostic demo retains its authored tour of engine behavior.
public final class RecordedSite {
  /// An editor destination, in tab order, with one-based source coordinates.
  public record EditorStart(Path file, int line, int column) {}

  /// Inclusive cell bounds for 3D and the first design layer to show in Top.
  public record SceneFrame(Camera camera, Extent extent, int topLayer) {}

  private record Sample(
      EditorStart editor,
      SceneFrame frame,
      RecordedServe serve,
      List<TilesRequest> tiles,
      List<Run> placedCells) {}

  private final Path root;
  private final Sample sample;
  private RecordedServe diagnosticServe;

  private RecordedSite(Path root, Sample sample) {
    this.root = root;
    this.sample = sample;
  }

  static RecordedSite diagnostic(Path root) {
    return new RecordedSite(root, null);
  }

  static RecordedSite sample(Path root, Path design, LanguageServer lsp) throws IOException {
    var elements = lsp.elements();
    var first =
        elements.stream()
            .filter(element -> design.equals(Path.of(element.path())))
            .min(Comparator.comparingInt(Element::first).thenComparingInt(Element::firstCharacter))
            .orElseThrow(() -> new IOException("No recorded elements in " + design));
    var bounds =
        elements.stream()
            .map(Element::box)
            .filter(Objects::nonNull)
            .reduce(RecordedSite::union)
            .orElseThrow(() -> new IOException("The example has no recorded cell bounds."));
    var serve = new RecordedServe(DemoScene.recordings(root));
    var requests = serve.sceneRequests();
    if (requests.isEmpty()) throw new IOException("The example has no recorded scene tiles.");
    var start = new EditorStart(design, first.first() + 1, first.firstCharacter() + 1);
    int top = first.box() == null ? bounds.minY() : first.box().minY();
    var placedCells =
        requests.stream().anyMatch(request -> request.layers().contains(SceneTile.Layer.DESIGN))
            ? List.<Run>of()
            : placedCells(lsp, elements);
    return new RecordedSite(
        root, new Sample(start, frame(bounds, top), serve, requests, placedCells));
  }

  private static List<Run> placedCells(LanguageServer language, List<Element> elements)
      throws IOException {
    var placed = new ArrayList<Run>();
    for (var element : elements) {
      var cells =
          language
              .elementCells(element.name())
              .orElseThrow(() -> new IOException("Missing recorded cells for " + element.name()));
      for (var run : cells.runs()) {
        if ("write".equals(run.role()))
          placed.add(
              new Run(
                  run.x(),
                  run.y(),
                  run.z(),
                  run.length(),
                  Role.WRITE,
                  List.of(element.name()),
                  run.block(),
                  false,
                  false));
      }
    }
    return List.copyOf(placed);
  }

  private static Box union(Box a, Box b) {
    return new Box(
        Math.min(a.minX(), b.minX()),
        Math.min(a.minY(), b.minY()),
        Math.min(a.minZ(), b.minZ()),
        Math.max(a.maxX(), b.maxX()),
        Math.max(a.maxY(), b.maxY()),
        Math.max(a.maxZ(), b.maxZ()));
  }

  private static SceneFrame frame(Box bounds, int topLayer) {
    // Include the contact with the ground and a strip of terrain around the design. Framing the
    // entire recorded tile would put underground cells ahead of what the builder came to see.
    var extent =
        new Extent(
            bounds.minX() - 1,
            bounds.minY() - 1,
            bounds.minZ() - 1,
            bounds.maxX() + 1,
            bounds.maxY(),
            bounds.maxZ() + 1);
    var camera =
        Camera.framing(
            new double[] {extent.minX(), extent.minY(), extent.minZ()},
            new double[] {extent.maxX(), extent.maxY(), extent.maxZ()},
            Math.toRadians(150),
            Math.toRadians(26));
    return new SceneFrame(camera, extent, topLayer);
  }

  public boolean diagnostic() {
    return sample == null;
  }

  public List<EditorStart> editorStart() {
    return diagnostic()
        ? List.of(
            new EditorStart(Path.of("plots/yard.ae"), 1, 1),
            new EditorStart(Path.of("site.ae"), 1, 1),
            new EditorStart(Path.of("plots/east.ae"), 11, 3))
        : List.of(sample.editor());
  }

  public Optional<SceneFrame> frame() {
    return diagnostic() ? Optional.empty() : Optional.of(sample.frame());
  }

  public Camera home() {
    return diagnostic() ? DemoScene.home() : sample.frame().camera();
  }

  public boolean hasSiteSettings() {
    return diagnostic() || sample.serve().hasSiteSettings();
  }

  /// Reuse the exact same replay for the inspector, drawing catalog and scene. A scene still has
  /// its own lifetime with the window, so reopening releases all previous meshes and buffers.
  public synchronized RecordedServe serve() {
    if (!diagnostic()) return sample.serve();
    if (diagnosticServe == null) diagnosticServe = new RecordedServe(DemoScene.recordings(root));
    return diagnosticServe;
  }

  public RecordedScene openScene() {
    var channel = serve();
    return diagnostic()
        ? DemoScene.open(channel)
        : new RecordedScene(
            new SceneClient(channel),
            channel.siteRoot(),
            sample.tiles(),
            Optional.empty(),
            sample.placedCells());
  }
}
