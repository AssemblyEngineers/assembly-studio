package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.Toolkit;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ExtensionSessionFailureTest {
  private static final String STUDIO_JAR = "META-INF/assembly/studio.jar";
  private static final String STUDIO_CLASS = "fixture/test/studio/Studio.class";

  private enum FailurePoint {
    CONSTRUCTION,
    STARTUP,
    REMOVED_API,
    MOUNT
  }

  private enum LoadPhase {
    STARTUP,
    MOUNT
  }

  @ParameterizedTest
  @EnumSource(FailurePoint.class)
  void rollsBackOnlyTheLifecycleStepsReached(FailurePoint point, @TempDir Path temporary)
      throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    if (point == FailurePoint.CONSTRUCTION) {
      var component = ExtensionFixtures.component(site);
      component.put(STUDIO_JAR, ExtensionFixtures.archive(Map.of(STUDIO_CLASS, new byte[] {0})));
      ExtensionFixtures.pin(site, component);
    }
    if (point == FailurePoint.REMOVED_API) {
      var component = ExtensionFixtures.component(site);
      component.put(
          STUDIO_JAR, ExtensionFixtures.archive(Map.of(STUDIO_CLASS, registersAKitFormat())));
      ExtensionFixtures.pin(site, component);
    }
    var host = new LifecycleHost(site);
    if (point == FailurePoint.STARTUP)
      host.duringStartup =
          () -> {
            throw new IllegalStateException("selection failed");
          };
    if (point == FailurePoint.MOUNT)
      host.duringMount =
          () -> {
            throw new IllegalStateException("host mount failed");
          };
    var session = open(host, temporary.resolve("state"), host.notices::add);
    try {
      session.ready().get(10, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(session.loadedModules().isEmpty());
        assertTrue(host.services.closed);
        assertTrue(host.context.actions().isEmpty());
        assertEquals(
            switch (point) {
              case CONSTRUCTION -> List.of();
              case STARTUP, REMOVED_API -> List.of("unmount");
              case MOUNT -> List.of("mount", "unmount", "selection removed");
            },
            host.events);
        assertEquals(1, host.notices.size());
        String operation =
            switch (point) {
              case STARTUP, REMOVED_API -> "startup";
              case CONSTRUCTION, MOUNT -> "construction";
            };
        var details = host.notices.getFirst().details();
        assertTrue(details.startsWith("Studio module " + operation));
        assertEquals(
            point == FailurePoint.REMOVED_API,
            details.contains("NoSuchMethodError") && details.contains("kitFormat"),
            details);
        if (point == FailurePoint.MOUNT) {
          assertEquals("Studio module started", host.statusAtUnmount);
          assertEquals("Studio module closed", host.status.getText());
        }
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(session::close);
    }
  }

  /// A module compiled against 1.8.0 that registers a kit format, which 2.0.0 removed.
  private static byte[] registersAKitFormat() {
    var context = ClassDesc.of("org.assemblyengine.studio.api.StudioContext");
    return ClassFile.of()
        .build(
            ClassDesc.of("fixture.test.studio.Studio"),
            type ->
                type.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER)
                    .withInterfaceSymbols(
                        ClassDesc.of("org.assemblyengine.studio.api.StudioModule"))
                    .withMethodBody(
                        ConstantDescs.INIT_NAME,
                        ConstantDescs.MTD_void,
                        ClassFile.ACC_PUBLIC,
                        code ->
                            code.aload(0)
                                .invokespecial(
                                    ConstantDescs.CD_Object,
                                    ConstantDescs.INIT_NAME,
                                    ConstantDescs.MTD_void)
                                .return_())
                    .withMethodBody(
                        "close",
                        ConstantDescs.MTD_void,
                        ClassFile.ACC_PUBLIC,
                        code -> code.return_())
                    .withMethodBody(
                        "start",
                        MethodTypeDesc.of(ConstantDescs.CD_void, context),
                        ClassFile.ACC_PUBLIC,
                        code ->
                            code.aload(1)
                                .aconst_null()
                                .invokeinterface(
                                    context,
                                    "kitFormat",
                                    MethodTypeDesc.of(
                                        ClassDesc.of("org.assemblyengine.studio.api.Registration"),
                                        ClassDesc.of(
                                            "org.assemblyengine.studio.api.Contributions$KitFormat")))
                                .pop()
                                .return_()));
  }

  @ParameterizedTest
  @EnumSource(LoadPhase.class)
  void lockChangeInNestedEventLoopDiscardsTheCandidate(LoadPhase phase, @TempDir Path temporary)
      throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var host = new LifecycleHost(site);
    var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    var nested = new CompletableFuture<Void>();
    Runnable pause =
        () -> {
          SwingUtilities.invokeLater(() -> nested.complete(null));
          loop.enter();
        };
    switch (phase) {
      case STARTUP -> host.duringStartup = pause;
      case MOUNT -> host.duringMount = pause;
    }
    var session =
        open(
            host,
            temporary.resolve("state"),
            problem -> {
              host.notices.add(problem);
              loop.exit();
            });
    try {
      nested.get(10, TimeUnit.SECONDS);
      Files.writeString(site.resolve("ae.lock"), "\n", StandardOpenOption.APPEND);
      session.ready().get(10, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(session.loadedModules().isEmpty(), "the candidate must never be published");
        assertTrue(host.context.isClosed());
        assertTrue(host.services.closed);
        assertTrue(host.context.actions().isEmpty());
        assertTrue(host.context.panes().isEmpty());
        assertFalse(host.mounted);
        var events =
            phase == LoadPhase.STARTUP
                ? List.of("unmount", "selection removed")
                : List.of("mount", "unmount", "selection removed");
        assertEquals(events, host.events);
        assertTrue(host.notices.getFirst().message().contains("ae.lock changed"));
        assertEquals(1, host.notices.size());
        if (phase == LoadPhase.MOUNT) {
          assertEquals("Studio module started", host.statusAtUnmount);
          assertEquals("Studio module closed", host.status.getText());
        }
        session.close();
        assertEquals(events, host.events);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        loop.exit();
        session.close();
      });
    }
  }

  @ParameterizedTest
  @EnumSource(LoadPhase.class)
  void forgetFromAnotherSiteDiscardsAnUnpublishedCandidate(LoadPhase phase, @TempDir Path temporary)
      throws Exception {
    Path state = temporary.resolve("state");
    var firstHost = new LifecycleHost(ExtensionFixtures.copy(temporary.resolve("first")));
    var secondHost = new LifecycleHost(ExtensionFixtures.copy(temporary.resolve("second")));
    var first = open(firstHost, state, firstHost.notices::add);
    first.ready().get(10, TimeUnit.SECONDS);
    String fingerprint = edt(() -> first.loadedModules().getFirst().fingerprint());
    var forgotten = new AtomicReference<CompletableFuture<Void>>();
    Runnable forget = () -> forgotten.set(first.forgetDecision(fingerprint));
    switch (phase) {
      case STARTUP -> secondHost.duringStartup = forget;
      case MOUNT -> secondHost.duringMount = forget;
    }

    var second = open(secondHost, state, secondHost.notices::add);
    try {
      second.ready().get(10, TimeUnit.SECONDS);
      forgotten.get().get(5, TimeUnit.SECONDS);
      assertTrue(edt(first::rememberedDecisions).get(5, TimeUnit.SECONDS).isEmpty());
      edt(() -> {
        assertEquals(1, first.loadedModules().size());
        assertTrue(firstHost.mounted);
        assertTrue(second.loadedModules().isEmpty());
        assertFalse(secondHost.mounted);
        assertTrue(secondHost.context.isClosed());
        assertTrue(secondHost.services.closed);
        assertTrue(secondHost.notices.isEmpty());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        second.close();
        first.close();
      });
    }
  }

  private static ExtensionSession open(LifecycleHost host, Path state, Consumer<Notice> invalidated)
      throws Exception {
    return edt(() -> {
      StudioTheme.install(Theme.DARK);
      var opened =
          new ExtensionSession(
              host.site, state, host, (name, fingerprint) -> true, host.notices::add, invalidated);
      opened.start();
      return opened;
    });
  }

  private static final class LifecycleHost implements ExtensionSession.Host, Workspace.Selection {
    private final Path site;
    private final TestModuleServices services = new TestModuleServices();
    private final List<String> events = new ArrayList<>();
    private final List<Notice> notices = new ArrayList<>();
    private Runnable duringStartup = () -> {};
    private Runnable duringMount = () -> {};
    private ModuleContext context;
    private JLabel status;
    private String statusAtUnmount;
    private boolean mounted;

    private LifecycleHost(Path site) {
      this.site = site;
    }

    @Override
    public ModuleContext createContext(String componentId) {
      context =
          new ModuleContext(site, this, new UnusedCamera(), services.bindings(), notices::add);
      return context;
    }

    @Override
    public Workspace.Selected current() {
      duringStartup.run();
      return new Workspace.Selected(List.of());
    }

    @Override
    public Registration listen(Consumer<Workspace.Selected> listener) {
      return () -> events.add("selection removed");
    }

    @Override
    public void started(ExtensionSession.LoadedModule module) {
      events.add("mount");
      var pane = (Container) module.context().panes().getFirst().content().get();
      status = (JLabel) pane.getComponent(0);
      duringMount.run();
      mounted = true;
    }

    @Override
    public void stopped(ExtensionSession.LoadedModule module) {
      events.add("unmount");
      if (status != null) statusAtUnmount = status.getText();
      mounted = false;
    }

    @Override
    public void loadNotices(List<Notice> notices) {
      this.notices.addAll(notices);
    }
  }

  private static final class UnusedCamera implements Workspace.Camera {
    @Override
    public Workspace.CameraPlace current() {
      throw new AssertionError("Unexpected camera read");
    }

    @Override
    public Registration listen(Consumer<Workspace.CameraPlace> listener) {
      throw new AssertionError("Unexpected camera listener");
    }

    @Override
    public void requestMove(Workspace.CameraPlace place) {
      throw new AssertionError("Unexpected camera move");
    }
  }

  private static <T> T edt(Callable<T> callback) throws Exception {
    var task = new FutureTask<>(callback);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
