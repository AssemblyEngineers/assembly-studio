package org.assemblyengine.studio.extensions;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;

/// The span types test extension, started in a copy of its hand-written site through Studio's own
/// module context, so tests in any package see what Studio would get from it. Call on a test
/// thread; the module itself runs on the event thread.
public final class SpanTypesFixture implements AutoCloseable {
  private static final String SITE = "/org/assemblyengine/studio/extensions/span-site/";
  private static final List<String> FILES = List.of("types.ae", "kits/stone.testkit");

  public final Path site;
  public final ModuleContext context;
  public final SpanTypesModule module;
  private final List<Consumer<Workspace.Selected>> selection = new ArrayList<>();

  private SpanTypesFixture(Path site) throws Exception {
    this.site = site;
    var started = new Object[2];
    SwingUtilities.invokeAndWait(() -> {
      var context =
          new ModuleContext(
              site,
              new Selection(),
              new Camera(),
              new TestModuleServices().bindings(),
              notice -> {});
      var module = new SpanTypesModule();
      module.start(context);
      started[0] = context;
      started[1] = module;
    });
    context = (ModuleContext) started[0];
    module = (SpanTypesModule) started[1];
    long deadline = System.nanoTime() + 10_000_000_000L;
    while (true) {
      var loaded = new boolean[1];
      SwingUtilities.invokeAndWait(() -> loaded[0] = !module.types().isEmpty());
      if (loaded[0]) break;
      if (System.nanoTime() > deadline)
        throw new AssertionError(
            "The test extension didn't read its structure types", module.failure);
      Thread.sleep(20);
    }
  }

  /// Copies the hand-written site into `directory` and starts the module there.
  public static SpanTypesFixture start(Path directory) throws Exception {
    Files.createDirectories(directory);
    for (var file : FILES) {
      var target = directory.resolve(file);
      Files.createDirectories(target.getParent());
      try (InputStream in = SpanTypesFixture.class.getResourceAsStream(SITE + file)) {
        if (in == null) throw new IOException("Missing test site file " + file);
        Files.copy(in, target);
      }
    }
    return new SpanTypesFixture(directory);
  }

  /// Selects an element, as the builder would, so the module draws it if it is one of its types.
  public void select(String element) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var selected =
          new Workspace.Selected(List.of(new Workspace.Element(element, Optional.of("types.ae"))));
      List.copyOf(selection).forEach(listener -> listener.accept(selected));
    });
  }

  public List<String> typeNames() {
    return module.types().stream().map(SpanTypesModule.SpanType::name).toList();
  }

  @Override
  public void close() {
    try {
      SwingUtilities.invokeAndWait(() -> {
        module.close();
        context.close();
      });
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (java.lang.reflect.InvocationTargetException failure) {
      throw new IllegalStateException(failure.getCause());
    }
  }

  private final class Selection implements Workspace.Selection {
    @Override
    public Workspace.Selected current() {
      return new Workspace.Selected(List.of());
    }

    @Override
    public Registration listen(Consumer<Workspace.Selected> listener) {
      selection.add(listener);
      return () -> selection.remove(listener);
    }
  }

  private static final class Camera implements Workspace.Camera {
    private final Workspace.CameraPlace place =
        new Workspace.CameraPlace(new Workspace.Point(0, 0, 0), new Workspace.Point(1, 1, 1));

    @Override
    public Workspace.CameraPlace current() {
      return place;
    }

    @Override
    public Registration listen(Consumer<Workspace.CameraPlace> listener) {
      return () -> {};
    }

    @Override
    public void requestMove(Workspace.CameraPlace place) {}
  }
}
