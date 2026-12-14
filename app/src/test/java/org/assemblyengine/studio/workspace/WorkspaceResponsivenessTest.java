package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.management.ThreadMXBean;
import java.awt.Component;
import java.awt.Container;
import java.awt.EventQueue;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.JViewport;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.EdtBenchmark;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Offscreen paint and real inputs on the complete workspace, with an Earthworks engine process.
class WorkspaceResponsivenessTest {
  private static final ShapeId PAD = new ShapeId("pads", 0, "box");
  private static final String SOLVE = "extension.earthworks.action.solve";
  private static final int FRAMES = 60;
  private static final int WIDTH = 1440;
  private static final int HEIGHT = 900;
  @TempDir Path temporary;

  @Test
  void measureRealWorkspace() throws Exception {
    assumeTrue("1".equals(System.getenv("STUDIO_MEASURE_EDT")), "Opt-in workstation benchmark");
    // Keep the same engine fixture and measured input stream for both workspace hosts.
    if (Boolean.getBoolean("studio.desktopBenchmark")) {
      Class.forName("org.assemblyengine.studio.workspace.StudioDesk")
          .getDeclaredMethod("install")
          .invoke(null);
    }
    var meter = new Meter();
    var workspace = openWorkspace(meter);
    var pixels = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    try (var focus = new DesignEditUndoTest.Focus()) {
      prepareGrade(workspace);
      measureInteractions(workspace, focus, pixels, meter);
    } finally {
      onEdt(() -> {
        try {
          workspace.view().dispose();
        } finally {
          EdtBenchmark.observe(null);
        }
      });
    }
  }

  private record BenchmarkWorkspace(Path site, WorkspaceView view, LanguageServerSession engine) {}

  private BenchmarkWorkspace openWorkspace(Meter meter) throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        path("AE_EARTHWORKS_FIXTURE", root.resolve("../assembly-earthworks/build/fixture"));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assertTrue(Files.isExecutable(ae), ae.toString());
    var site = copySite(fixture);
    var state = temporary.resolve("studio");
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    var model = DemoSite.openLocal(site);
    var engine = (LanguageServerSession) model.lsp();
    try {
      onEdt(() -> {
        EdtBenchmark.observe(meter::sample);
        StudioTheme.install(Theme.DARK);
      });
      var view =
          edt(() -> new WorkspaceView(model, ignored -> {}, ignored -> {}, null, preferences));
      return new BenchmarkWorkspace(site, view, engine);
    } catch (Exception | Error failure) {
      onEdt(() -> EdtBenchmark.observe(null));
      throw failure;
    }
  }

  private static void prepareGrade(BenchmarkWorkspace workspace) throws Exception {
    var view = workspace.view();
    var engine = workspace.engine();
    WorkspaceTestSupport.awaitLoaded(view);
    edt(view::extensionSession).ready().get(30, TimeUnit.SECONDS);
    EngineWaits.awaitResponsive(engine, 60);
    engine
        .setContext(
            LanguageContext.Change.select(selector(workspace.site().resolve(".ae/snapshots"))),
            LanguageContext.Change.select(selector(workspace.site().resolve(".ae/registry"))))
        .get(60, TimeUnit.SECONDS);
    await(
        () -> engine.elements().stream().anyMatch(element -> element.name().equals("grade")),
        "grade compiled");
    onEdt(() -> {
      view.setSize(WIDTH, HEIGHT);
      view.reveal("grade");
    });
    await(
        () ->
            edt(() ->
                view.elementInspector().currentMembers() != null
                    && view.shapesForTest().contains(PAD)),
        "Inspector fields and pad grips");
  }

  private static void measureInteractions(
      BenchmarkWorkspace workspace,
      DesignEditUndoTest.Focus focus,
      BufferedImage pixels,
      Meter meter)
      throws Exception {
    var view = workspace.view();
    var preview = edt(view::view3dPane);
    var source = edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
    onEdt(() -> {
      view.shapesForTest().select(PAD, view);
      layout(view);
      paint(view, pixels);
    });
    for (var mode : new ViewMode[] {ViewMode.SCENE, ViewMode.PLAN, ViewMode.ELEVATION}) {
      onEdt(() -> {
        preview.setMode(mode);
        if (mode == ViewMode.PLAN) preview.sliceView().setLayerY(-60);
        if (mode == ViewMode.ELEVATION) preview.sliceView().setSectionZ(7);
        layout(view);
        paint(preview, pixels);
      });
      gripDrag(view, preview, source, focus, pixels, meter, mode);
    }
    switchViews(view, preview, pixels, meter);
    inspectorEdit(view, source, pixels, meter);
    solve(view, pixels, meter);
    scroll(view, pixels, meter);
    type(preview, source, focus, pixels, meter, workspace.engine());
  }

  private static void gripDrag(
      WorkspaceView view,
      View3dPane preview,
      RSyntaxTextArea source,
      DesignEditUndoTest.Focus focus,
      BufferedImage pixels,
      Meter meter,
      ViewMode mode)
      throws Exception {
    var target = edt(() -> mode == ViewMode.SCENE ? preview : preview.sliceView());
    var start =
        edt(() -> {
          view.shapesForTest().select(PAD, view);
          if (mode != ViewMode.SCENE) {
            preview.showSelectionInView();
            layout(view);
          }
          focus.focus(target);
          var shape = view.shapesForTest().currentShape().orElseThrow();
          var box = ((MemberValue.BoxValue) shape.value()).span();
          double east = box.max().x() + 1.0;
          double south = box.max().z() + 1.0;
          double top = shape.footprint() ? shape.footprintY() : box.max().y() + 1.0;
          return switch (mode) {
            case SCENE -> scenePixel(preview, east, top, south);
            case PLAN, ELEVATION -> preview.sliceView().shapePixel(east, top, south);
            default -> throw new AssertionError(mode);
          };
        });
    String original = edt(source::getText);
    meter.start("drag-" + mode);
    onEdt(() -> {
      mouse(target, MouseEvent.MOUSE_PRESSED, start[0], start[1]);
      assertTrue(
          preview.readoutText().contains("corner"),
          () ->
              mode
                  + " did not focus a corner grip at "
                  + java.util.Arrays.toString(start)
                  + " in "
                  + target.getSize()
                  + ": "
                  + preview.readoutText());
    });
    for (int i = 1; i <= FRAMES; i++) {
      int offset = i;
      frame(() -> {
        mouse(target, MouseEvent.MOUSE_DRAGGED, start[0] + offset, start[1] + offset / 3);
        paint(preview, pixels);
      });
    }
    meter.steadyEnd();
    onEdt(() -> mouse(target, MouseEvent.MOUSE_RELEASED, start[0] + FRAMES, start[1] + FRAMES / 3));
    await(() -> edt(() -> !original.equals(source.getText())), "grip changed source in " + mode);
    await(
        () ->
            edt(() ->
                view.elementInspector().currentMembers() != null
                    && preview.selectedGripUnavailable() == null),
        "grips returned after " + mode);
    meter.stop();
    onEdt(() -> source.replaceRange(original, 0, source.getDocument().getLength()));
    await(
        () ->
            edt(() ->
                view.elementInspector().currentMembers() != null
                    && preview.selectedGripUnavailable() == null),
        "original grips restored after " + mode);
  }

  private static void type(
      View3dPane preview,
      RSyntaxTextArea source,
      DesignEditUndoTest.Focus focus,
      BufferedImage pixels,
      Meter meter,
      LanguageServerSession engine)
      throws Exception {
    int at = edt(() -> source.getText().indexOf("level ="));
    assertTrue(at >= 0);
    onEdt(() -> {
      focus.focus(source);
      source.setCaretPosition(at);
    });
    int length = edt(() -> source.getDocument().getLength());
    meter.start("typing");
    for (int i = 0; i < FRAMES; i++)
      frame(() -> {
        focus.type(source, ' ');
        paint(source, pixels);
        paint(preview, pixels);
      });
    meter.steadyEnd();
    assertEquals(length + FRAMES, edt(() -> source.getDocument().getLength()));
    await(() -> !engine.checkingDesign(), "typed design checked");
    meter.stop();
  }

  private static void switchViews(
      WorkspaceView view, View3dPane preview, BufferedImage pixels, Meter meter) throws Exception {
    var modes = new ViewMode[] {ViewMode.SCENE, ViewMode.PLAN, ViewMode.ELEVATION};
    var site = edt(() -> tree(view));
    assertNotNull(site);
    meter.start("views-and-selection");
    for (int i = 0; i < 12; i++) {
      var element = i % 2 == 0 ? "berm" : "grade";
      var mode = modes[i % modes.length];
      frame(() -> {
        preview.setMode(mode);
        site.setSelectionPath(SiteTreeTest.path(site, "element:" + element));
      });
      await(
          () ->
              edt(() -> {
                var members = view.elementInspector().currentMembers();
                return members != null && members.members().element().name().equals(element);
              }),
          "members of " + element);
      frame(() -> {
        layout(view);
        paint(view, pixels);
      });
    }
    meter.stop();
  }

  private static void inspectorEdit(
      WorkspaceView view, RSyntaxTextArea source, BufferedImage pixels, Meter meter)
      throws Exception {
    var field = edt(() -> (JTextField) named(view.elementInspector(), "field-cut_slope"));
    assertNotNull(field);
    meter.start("inspector-edit");
    onEdt(() -> {
      field.setText("3/4");
      field.postActionEvent();
    });
    await(
        () ->
            edt(() ->
                source.getText().contains("cut_slope = 3/4")
                    && view.elementInspector().currentMembers() != null),
        "edited Inspector ready");
    frame(() -> {
      layout(view);
      paint(view.elementInspector(), pixels);
    });
    meter.stop();
  }

  private static void solve(WorkspaceView view, BufferedImage pixels, Meter meter)
      throws Exception {
    onEdt(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int at = source.getText().indexOf("level = -60");
      assertTrue(at >= 0);
      source.replaceRange("level = -61", at, at + "level = -60".length());
      view.reveal("grade");
    });
    await(() -> edt(() -> view.unavailableReason(SOLVE) == null), "Solve available");
    meter.start("solve-review");
    onEdt(() -> view.run(SOLVE));
    await(
        () -> edt(() -> view.proposals().isOpen() && !view.proposals().busy()),
        "real solve opened Review");
    frame(() -> {
      layout(view);
      paint(view, pixels);
    });
    meter.stop();
    onEdt(() -> view.run(ProposalController.REJECT));
    await(() -> edt(() -> !view.proposals().isOpen()), "Review closed");
  }

  private static void scroll(WorkspaceView view, BufferedImage pixels, Meter meter)
      throws Exception {
    var tree = edt(() -> tree(view));
    assertNotNull(tree);
    var viewport = (JViewport) tree.getParent();
    onEdt(() -> {
      layout(view);
      paint(viewport, pixels);
    });
    assertTrue(edt(tree::getRowCount) >= 2_000, "Expanded Site tree needs at least 2,000 rows");
    meter.start("site-scroll");
    for (int i = 1; i <= FRAMES; i++) {
      int row = i * 30;
      frame(() -> {
        tree.scrollRowToVisible(row);
        paint(viewport, pixels);
      });
    }
    meter.stop();
  }

  private Path copySite(Path source) throws Exception {
    var site = temporary.resolve("site");
    try (var paths = Files.walk(source)) {
      for (var path : paths.toList()) {
        var relative = source.relativize(path);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    for (int i = 0; i < 2_000; i++)
      Files.writeString(site.resolve("survey-" + i + ".txt"), "Survey note\n");
    return site.toRealPath();
  }

  private static JTree tree(Component component) {
    if (component instanceof JTree found) return found;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = tree(child);
        if (found != null) return found;
      }
    return null;
  }

  private static void onEdt(Runnable action) throws Exception {
    edt(() -> {
      action.run();
      return null;
    });
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    EventQueue.invokeLater(task);
    return task.get(60, TimeUnit.SECONDS);
  }

  private static void frame(Runnable action) throws Exception {
    long start = System.nanoTime();
    onEdt(action);
    TimeUnit.NANOSECONDS.sleep(Math.max(0, 16_666_667 - (System.nanoTime() - start)));
  }

  private static void paint(Component component, BufferedImage pixels) {
    var graphics = pixels.createGraphics();
    try {
      graphics.setClip(0, 0, component.getWidth(), component.getHeight());
      component.paint(graphics);
    } finally {
      graphics.dispose();
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static double[] scenePixel(View3dPane pane, double x, double y, double z) {
    var m = pane.camera().viewProjection((double) pane.getWidth() / pane.getHeight());
    double w = m[3] * x + m[7] * y + m[11] * z + m[15];
    return new double[] {
      ((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * pane.getWidth() / 2,
      (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * pane.getHeight() / 2
    };
  }

  private static void mouse(Component target, int type, double x, double y) {
    target.dispatchEvent(
        new MouseEvent(
            target,
            type,
            System.currentTimeMillis(),
            type == MouseEvent.MOUSE_RELEASED ? 0 : MouseEvent.BUTTON1_DOWN_MASK,
            (int) Math.round(x),
            (int) Math.round(y),
            1,
            false,
            type == MouseEvent.MOUSE_DRAGGED ? MouseEvent.NOBUTTON : MouseEvent.BUTTON1));
  }

  private static Path path(String variable, Path fallback) {
    return Path.of(System.getenv().getOrDefault(variable, fallback.toString()));
  }

  private static String selector(Path directory) throws Exception {
    try (var paths = Files.list(directory)) {
      return paths
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .findFirst()
          .orElseThrow()
          .substring(0, 12);
    }
  }

  private static void await(Callable<Boolean> ready, String what) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!ready.call()) {
      assertTrue(System.nanoTime() < deadline, "Timed out: " + what);
      Thread.sleep(20);
    }
  }

  @Name("org.assemblyengine.studio.SlowEdtDispatch")
  @StackTrace(false)
  private static final class SlowDispatch extends Event {
    String scenario;

    @Timespan(Timespan.NANOSECONDS)
    long wallNanos;
  }

  private static final class Meter {
    private final ThreadMXBean allocations = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private String scenario;
    private long started;
    private long bytesBefore;
    private long cpuBefore;
    private long worst;
    private long steadyWorst;
    private long slow;
    private long events;

    void start(String name) throws Exception {
      onEdt(() -> {
        scenario = name;
        started = System.nanoTime();
        bytesBefore = allocations.getCurrentThreadAllocatedBytes();
        cpuBefore = allocations.getCurrentThreadCpuTime();
        steadyWorst = worst = slow = events = 0;
      });
    }

    void steadyEnd() throws Exception {
      onEdt(() -> steadyWorst = worst);
    }

    void stop() throws Exception {
      var result =
          edt(() -> {
            long bytes = allocations.getCurrentThreadAllocatedBytes() - bytesBefore;
            long cpu = allocations.getCurrentThreadCpuTime() - cpuBefore;
            assertTrue(events != 0, "No EDT dispatches measured for " + scenario);
            long elapsed = System.nanoTime() - started;
            var resultLine =
                String.format(
                    Locale.ROOT,
                    "EDT %-20s max=%7.2f ms  steady=%6.2f ms  >16ms=%3d/%-4d  "
                        + "CPU=%7.2f ms  %7.2f MiB/s  %7.2f MiB  %6.2f s",
                    scenario,
                    worst / 1e6,
                    steadyWorst / 1e6,
                    slow,
                    events,
                    cpu / 1e6,
                    (bytes / 1048576.0) / (elapsed / 1e9),
                    bytes / 1048576.0,
                    elapsed / 1e9);
            scenario = null;
            return resultLine;
          });
      System.out.println(result);
    }

    private void sample(long elapsed) {
      if (scenario == null) return;
      worst = Math.max(worst, elapsed);
      events++;
      if (elapsed > 16_000_000) {
        slow++;
        var event = new SlowDispatch();
        event.scenario = scenario;
        event.wallNanos = elapsed;
        event.commit();
      }
    }
  }
}
