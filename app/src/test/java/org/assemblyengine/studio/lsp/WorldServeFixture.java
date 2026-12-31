package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.ConversionPreview;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ProcessRunner;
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
    var preview =
        ConversionPreview.read(
            run(
                engine,
                root,
                List.of("world", "convert", "--assembly", assembly, "--preview", "--json")),
            0,
            root,
            ConversionPreview.Operation.CONVERT,
            assembly);
    assertEquals(List.of(), preview.refusals());
    var result =
        run(
            engine,
            root,
            List.of(
                "world",
                "convert",
                "--assembly",
                assembly,
                "--confirm",
                preview.fingerprint(),
                "--json"));
    assertEquals("converted", ConversionPreview.report(result, 0, "converted").status());
    assertEquals(assembly, scope(executable, root).inspection().assembly().name());
    return root;
  }

  private static String run(Engine engine, Path root, List<String> arguments) {
    var result =
        new ProcessRunner(16 * 1024 * 1024)
            .run(new Invocation(engine.executable(), root, arguments, engine));
    return assertInstanceOf(ProcessRunner.Completed.class, result).stdout();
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
