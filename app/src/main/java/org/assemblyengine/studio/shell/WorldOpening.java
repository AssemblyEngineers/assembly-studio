package org.assemblyengine.studio.shell;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineLocator;
import org.assemblyengine.studio.cli.WorldConversion.Layout;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.jspecify.annotations.Nullable;

/// The welcome screen and the opening worker must agree on what can be selected. A recent folder
/// check only offers a choice. Each open needs its own inspection before reading files.
public enum WorldOpening {
  LEGACY,
  WORLDS;

  public DemoSite read(Path selected, @Nullable StudioPreferences preferences) throws IOException {
    if (this == LEGACY) return DemoSite.openLocal(selected);
    var root = NewerWorld.inspectionRoot(selected).orElse(null);
    if (root == null) return DemoSite.openLocal(selected);
    // A shortcut to the world folder is a selection, not a link inside the world. Inspect the
    // physical root so its headers, declaration and documents still undergo the normal checks.
    var alias =
        selected.toAbsolutePath().normalize().equals(root) && Files.isSymbolicLink(selected);
    var physical = alias ? selected.toRealPath() : selected;
    var engine = engine(preferences, root);
    var result = new WorldInspect().read(engine, physical);
    if (alias && !selected.toRealPath().equals(physical))
      throw new IOException("The selected folder changed during inspection: " + selected);
    return switch (result) {
      case WorldInspection.World world -> DemoSite.openWorld(world);
      case WorldInspection.Newer newer ->
          throw new IOException(root.resolve(newer.path()).toString(), new NewerWorld.Refused());
      case WorldInspection.Invalid invalid ->
          throw new IOException(root.resolve(invalid.path()) + ": " + invalid.reason());
      case WorldInspection.Interrupted interrupted -> throw new Interrupted(root, interrupted);
      case WorldInspection.Convertible site -> throw new IOException(root + ": " + site.reason());
    };
  }

  /// Reopening crosses an asynchronous boundary. Even an original site needs a fresh inspection
  /// here, because the ordinary legacy open path intentionally accepts older Engines.
  public DemoSite reopen(Layout expected, @Nullable StudioPreferences preferences)
      throws IOException {
    var root = expected.root();
    if (this == WORLDS && root.equals(root.toRealPath())) {
      var result = new WorldInspect().readRoot(engine(preferences, root), root);
      if (result instanceof WorldInspection.Convertible site
          && expected.assembly() == null
          && site.name().equals(expected.world())) return DemoSite.openLocal(root);
      if (result instanceof WorldInspection.World world
          && world.format().world().equals(expected.world())
          && world.assembly().name().equals(expected.assembly())) return DemoSite.openWorld(world);
      if (result instanceof WorldInspection.Interrupted interrupted)
        throw new Interrupted(root, interrupted);
    }
    throw new IOException(
        "The folder changed after inspection. Open it again to review it: " + root);
  }

  /// An interruption offers a separate review. Opening itself never runs recovery.
  public static final class Interrupted extends IOException {
    private static final long serialVersionUID = 1;
    private final Path root;

    private Interrupted(Path root, WorldInspection.Interrupted interrupted) {
      super(
          root.resolve(interrupted.path())
              + ": "
              + interrupted.reason()
              + " Run "
              + interrupted.recovery()
              + " in "
              + root
              + " before opening this world.");
      this.root = root;
    }

    public Path root() {
      return root;
    }
  }

  public static Engine engine(@Nullable StudioPreferences preferences, Path root)
      throws IOException {
    var remembered = preferences == null ? null : preferences.enginePath().orElse(null);
    var runtimes = preferences == null ? null : preferences.runtimesDirectory();
    return EngineLocator.locate(remembered, runtimes)
        .orElseThrow(() ->
            new IOException(
                root + ": Choose an Engine that reads and writes world format 2 in Settings."));
  }
}
