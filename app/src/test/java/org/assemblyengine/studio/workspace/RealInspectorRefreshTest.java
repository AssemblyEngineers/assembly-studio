package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RealInspectorRefreshTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  @TempDir Path root;

  @Test
  void workspaceUndoAndEditorChangesRefreshTheSelectedElementsFields() throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    root = root.toRealPath();
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    Files.writeString(
        root.resolve("site.ae"),
        """
        site sample {
          language = 1
          dimension = "minecraft:overworld"
          bounds = {
            min = [790, 60, 790]
            max = [850, 80, 850]
          }
          uses = []
        }
        """);
    var original =
        """
        cells crossing {
          box = {
            min = [800, 64, 800]
            max = [802, 64, 802]
          }
          block = "minecraft:stone"
        }
        """;
    Files.writeString(root.resolve("crossing.ae"), original);
    var site = DemoSite.openLocal(root);
    var session = (LanguageServerSession) site.lsp();
    var viewRef = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      viewRef.set(new WorkspaceView(site));
    });
    var view = viewRef.get();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var bound = new CompletableFuture<Void>();
      var unsubscribe =
          session.onChange(() -> {
            if (session.elements().stream().anyMatch(element -> element.name().equals("crossing")))
              bound.complete(null);
          });
      try {
        session.connect(List.of(AE.toString(), "serve"), root);
        bound.get(60, TimeUnit.SECONDS);
      } finally {
        unsubscribe.run();
      }
      var inspector = edt(() -> find(view, ElementInspector.class));
      String stone = "minecraft:stone", dirt = "minecraft:dirt";
      SwingUtilities.invokeAndWait(() -> view.reveal("crossing"));
      var originalForm = new FormValues(stone, "3×1×3", "802");
      awaitForm(view, inspector, originalForm);
      WorkspaceTestSupport.awaitLoaded(view);

      submit(inspector, "Box Max X", "803");
      awaitForm(view, inspector, new FormValues(stone, "4×1×3", "803"));
      SwingUtilities.invokeAndWait(() -> view.run("edit.undo-workspace-edit"));
      awaitForm(view, inspector, originalForm);
      assertEquals(original, edt(() -> view.editorPanel().currentText()));

      submit(inspector, "field-block", dirt);
      awaitForm(view, inspector, new FormValues(dirt, "3×1×3", "802"));
      SwingUtilities.invokeAndWait(() -> view.run("edit.undo-workspace-edit"));
      awaitForm(view, inspector, originalForm);
      assertEquals(original, edt(() -> view.editorPanel().currentText()));

      SwingUtilities.invokeAndWait(() -> {
        var editor = findDesignEditor(view);
        int caret = editor.getCaretPosition();
        editor.setText(original.replace("max = [802", "max = [804").replace(stone, dirt));
        editor.setCaretPosition(caret);
      });
      awaitForm(view, inspector, new FormValues(dirt, "5×1×3", "804"));
      assertEquals("crossing", edt(inspector::shownElement));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void savedSolveBecomesStaleAndNotifiesTheLoadedExtensionAfterAnEdit(Theme theme)
      throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    var open = ExtensionUiFixture.open(root.resolve(theme.id()), theme, null, AE);
    var view = open.view();
    try {
      var site = open.site().root();
      installTraceSolution(site);
      var session = (LanguageServerSession) open.site().lsp();
      var settings = Path.of("settings.ae");
      String text = Files.readString(site.resolve(settings));
      session.openDocument(settings, text);
      awaitElement(session, "sample");
      WorkspaceTestSupport.awaitLoaded(view);
      var current = new CompletableFuture<Void>();
      var stale = new CompletableFuture<Void>();
      var registration =
          ExtensionUiFixture.edt(() -> {
            var context = view.extensionSession().loadedModules().getFirst().context();
            var selection = context.selection();
            var listener =
                selection.listen(selected -> {
                  if (selected.elements().size() != 1) return;
                  var element = selected.elements().getFirst();
                  if (!"sample".equals(element.id())) return;
                  switch (element.solved().get("solution")) {
                    case CURRENT -> current.complete(null);
                    case STALE -> stale.complete(null);
                    case null, default -> {}
                  }
                });
            view.reveal("sample");
            var selected = selection.current();
            if (selected.elements().size() == 1) {
              var element = selected.elements().getFirst();
              if ("sample".equals(element.id())
                  && element.solved().get("solution") == SolveState.CURRENT) current.complete(null);
            }
            return listener;
          });
      try {
        current.get(30, TimeUnit.SECONDS);
        SwingUtilities.invokeAndWait(
            () -> session.changeDocument(settings, text.replace("0.5", "0.75")));
        stale.get(30, TimeUnit.SECONDS);
        ExtensionUiFixture.edt(() -> {
          var context = view.extensionSession().loadedModules().getFirst().context();
          assertEquals(
              Map.of("solution", SolveState.STALE),
              context.selection().current().elements().getFirst().solved());
          var content = context.inspectorSections().getFirst().content().get();
          var status = (JLabel) ExtensionUiFixture.named(content, "fixture.test.solve-status");
          assertEquals("Changed since the last solve", status.getText());
          return null;
        });
      } finally {
        SwingUtilities.invokeAndWait(registration::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void liveInspectorShowsPresentationFromTheLoadedExtensionInEveryTheme() throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var open = ExtensionUiFixture.open(root.resolve(theme.id()), theme, null, AE);
      var site = open.site().root();
      var view = open.view();
      try {
        var session = (LanguageServerSession) open.site().lsp();
        awaitElement(session, "sample");
        WorkspaceTestSupport.awaitLoaded(view);
        var inspector =
            edt(() -> {
              view.reveal("sample");
              return find(view, ElementInspector.class);
            });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (edt(() -> numberField(inspector, "field-supports-0-depth")) == null) {
          assertTrue(System.nanoTime() < deadline, "The Inspector did not load the test piece.");
          Thread.sleep(25);
        }
        for (int width : List.of(1540, 420)) {
          var image = edt(() -> presentationScreenshot(inspector, width));
          ImageIO.write(
              image,
              "png",
              output
                  .resolve("inspector-presentation-" + width + "-" + theme.id() + ".png")
                  .toFile());
        }
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private static void awaitElement(LanguageServerSession session, String name) throws Exception {
    var bound = new CompletableFuture<Void>();
    Runnable check =
        () -> {
          if (session.state() == LanguageServer.State.READY
              && session.elements().stream().anyMatch(element -> name.equals(element.name())))
            bound.complete(null);
        };
    var stop = session.onChange(check);
    try {
      check.run();
      bound.get(60, TimeUnit.SECONDS);
    } finally {
      stop.run();
    }
  }

  private static BufferedImage presentationScreenshot(ElementInspector inspector, int width) {
    var form = assertInstanceOf(JComponent.class, named(inspector, "memberForm"));
    var choice = assertInstanceOf(DescribedMenu.class, named(form, "field-mode"));
    var selected = choice.combo().getSelectedItem();
    assertTrue(selected instanceof DescribedMenu.Option<?>, String.valueOf(selected));
    assertEquals("bridge", ((DescribedMenu.Option<?>) selected).value());
    assertEquals(List.of("At ground level", "In a tunnel", "On a bridge"), choiceLabels(choice));
    var number = numberField(form, "field-supports-0-depth");
    assertNotNull(number);
    var depth = number.input();
    assertEquals("3", depth.getText(), "The default is shown in the field.");
    var unit =
        assertInstanceOf(JLabel.class, depth.getClientProperty("JTextField.trailingComponent"));
    assertEquals("blocks", unit.getText());
    for (var listener : depth.getFocusListeners())
      listener.focusGained(new FocusEvent(depth, FocusEvent.FOCUS_GAINED));
    var help =
        assertInstanceOf(javax.swing.JTextArea.class, named(inspector, "inspectorSettingHelp"));
    assertTrue(help.isVisible());
    assertEquals(
        "How far the support extends below the surface.  Default 3 blocks.", help.getText());
    int height = width == 420 ? 280 : 460;
    inspector.setSize(width, height);
    layout(inspector);
    var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, depth);
    var field =
        SwingUtilities.convertRectangle(depth, new Rectangle(depth.getSize()), viewport.getView());
    var visible = viewport.getViewRect();
    if (!visible.contains(field))
      viewport.setViewPosition(new Point(0, Math.max(0, field.y + field.height - visible.height)));
    assertTrue(viewport.getViewRect().contains(field));
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      inspector.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static NumberField numberField(Component root, String name) {
    if (root instanceof NumberField field && name.equals(field.input().getName())) return field;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = numberField(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static List<String> choiceLabels(DescribedMenu<?> choice) {
    var result = new ArrayList<String>();
    for (int i = 0; i < choice.combo().getItemCount(); i++) {
      var item = choice.combo().getItemAt(i);
      if (!(item instanceof DescribedMenu.Option<?> option))
        throw new AssertionError("The described menu option is missing.");
      result.add(option.label());
    }
    return result;
  }

  private static void layout(Container component) {
    component.doLayout();
    for (var child : component.getComponents())
      if (child instanceof Container container) layout(container);
  }

  private static void installTraceSolution(Path site) throws Exception {
    var output = site.resolve("solve.log");
    var process =
        new ProcessBuilder(
                AE.toString(),
                "--json",
                "solve",
                "sample",
                "--component",
                "fixture.test",
                "--solver",
                "trace")
            .directory(site.toFile())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start();
    try {
      assertTrue(process.waitFor(30, TimeUnit.SECONDS), "fixture solve timed out");
      var events = Files.readAllLines(output);
      assertEquals(0, process.exitValue(), () -> String.join("\n", events));
      var event = Json.object(Json.parse(events.getLast()));
      var result = Json.object(event.get("result"));
      assertEquals("done", result.get("outcome"));
      var edit = Json.object(result.get("edit"));
      var file = Json.object(Json.array(edit.get("documentChanges")).getFirst());
      assertEquals("solvedFile", file.get("kind"));
      var from = Path.of(URI.create((String) file.get("oldUri")));
      var to = Path.of(URI.create((String) file.get("newUri")));
      assertEquals(site.toRealPath().resolve("data/solved/sample.solution"), to);
      Files.createDirectories(to.getParent());
      Files.copy(from, to);
    } finally {
      process.destroyForcibly();
      Files.deleteIfExists(output);
    }
  }

  private record FormValues(String block, String boxSize, String maximumX) {}

  private static void submit(ElementInspector inspector, String name, String value)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var field = assertInstanceOf(JTextField.class, named(inspector, name));
      field.setText(value);
      field.postActionEvent();
    });
  }

  private static void awaitForm(WorkspaceView view, ElementInspector inspector, FormValues expected)
      throws Exception {
    var expectedControls = expected;
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (true) {
      var actual =
          edt(() -> {
            var row = named(inspector, "shape-box--1-null");
            var controls =
                new FormValues(
                    fieldText(inspector, "field-block"), boxSize(row), fieldText(row, "Box Max X"));
            String source = view.editorPanel().currentText();
            // A submitted field shows the typed text even before the engine accepts the edit.
            boolean sourceAgrees =
                source != null
                    && source.contains("block = \"" + expected.block() + "\"")
                    && source.contains("max = [" + expected.maximumX() + ", 64, 802]");
            return new Observed(controls, sourceAgrees);
          });
      if (actual.sourceAgrees() && expectedControls.equals(actual.controls())) return;
      assertTrue(
          System.nanoTime() < deadline,
          () -> "Expected " + expectedControls + ", observed " + actual);
      Thread.sleep(25);
    }
  }

  private record Observed(FormValues controls, boolean sourceAgrees) {}

  private static String fieldText(Component root, String name) {
    return root != null && named(root, name) instanceof JTextField field ? field.getText() : null;
  }

  private static String boxSize(Component root) {
    if (root instanceof JLabel label && label.getText() != null && label.getText().contains("×"))
      return label.getText();
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = boxSize(child);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static RSyntaxTextArea findDesignEditor(Component component) {
    if (component instanceof RSyntaxTextArea editor && editor.getText().contains("cells crossing"))
      return editor;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findDesignEditor(child);
        if (found != null) return found;
      }
    return null;
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }
}
