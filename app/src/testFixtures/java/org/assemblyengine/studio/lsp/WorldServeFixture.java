package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.ConversionPreview;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.WorldConversion;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.workspace.site.SiteScope;

/// Live tests own their disposable copies. The Engine converts each original site once.
public final class WorldServeFixture {
  private WorldServeFixture() {}

  public static Path convert(Path executable, Path site) throws IOException {
    return convert(executable, site, "bay");
  }

  public static Path convert(Path executable, Path site, String assembly) throws IOException {
    var root = site.toRealPath();
    var engine = Engine.of(executable);
    var conversion = new WorldConversion(engine, root, new MutationRuns(), new DisposableSite());
    try (var review = conversion.convert(assembly)) {
      assertEquals(List.of(), review.refusals());
      assertEquals("converted", review.confirm().report().orElseThrow().status());
    }
    assertEquals(assembly, scope(executable, root).inspection().assembly().name());
    return root;
  }

  public static WorldConversion.Outcome undo(Path executable, Path site) throws IOException {
    var conversion =
        new WorldConversion(
            Engine.of(executable), site.toRealPath(), new MutationRuns(), new DisposableSite());
    try (var review = conversion.undo()) {
      return review.confirm();
    }
  }

  /// A newly copied fixture has no open editors, pending commands or saved preferences.
  private static final class DisposableSite implements WorldConversion.Session {
    @Override
    public void closeAndWait(Path root) {}

    @Override
    public List<ConversionPreview.Finding> refusals(Path root) {
      return List.of();
    }

    @Override
    public void reopen(WorldConversion.Layout layout, WorldInspection.Result inspection) {}
  }

  public static SiteScope scope(Path executable, Path selected) throws IOException {
    var world =
        assertInstanceOf(
            WorldInspection.World.class,
            new WorldInspect().read(Engine.of(executable), selected.toRealPath()));
    return new SiteScope(world.format().root(), world);
  }

  public static LanguageServerSession connect(Path executable, Path selected) throws IOException {
    var session = new LanguageServerSession();
    scope(executable, selected).connect(session, Engine.of(executable));
    return session;
  }
}
