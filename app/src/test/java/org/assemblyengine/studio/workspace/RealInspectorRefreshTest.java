package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RealInspectorRefreshTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  private static final String DEPTH_DESCRIPTION = "How far the support extends below the surface.";
  private static final String DEPTH_DEFAULT = "Default 3 blocks.";
  @TempDir Path root;

  @Test
  void workspaceUndoAndEditorChangesRefreshTheSelectedElementsFields() throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    var state = root.resolve("state");
    root = Files.createDirectory(root.resolve("site")).toRealPath();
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
    WorldServeFixture.convert(AE, root);
    var scope = WorldServeFixture.scope(AE, root);
    var site = DemoSite.openWorld(scope.inspection());
    var session = (LanguageServerSession) site.lsp();
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setEnginePath(AE);
    preferences.setSiteTrust(root, true);
    var viewRef = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      viewRef.set(
          WorkspaceView.of(site).changeTheme(ignored -> {}).preferences(preferences).build());
    });
    var view = viewRef.get();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitElement(session, "bay.crossing");
      var inspector = edt(() -> find(view, ElementInspector.class));
      String stone = "minecraft:stone", dirt = "minecraft:dirt";
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.crossing"));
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
      assertEquals("bay.crossing", edt(() -> InspectorTestHooks.shownElement(inspector)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void savedSolveBecomesStaleAndNotifiesTheLoadedExtensionAfterAnEdit(Theme theme)
      throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    var open = ExtensionUiFixture.openWorld(root.resolve(theme.id()), theme, AE);
    var view = open.view();
    try {
      var site = open.site().root();
      var session = (LanguageServerSession) open.site().lsp();
      awaitElement(session, "bay.sample");
      installTraceSolution(view, session, site);
      var settings = Path.of("bay/settings.ae");
      String text = Files.readString(site.resolve(settings));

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
            view.reveal("bay.sample");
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
        SwingUtilities.invokeAndWait(() -> {
          session.openDocument(settings, text);
          session.changeDocument(settings, text.replace("0.5", "0.75"));
        });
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
      var open = ExtensionUiFixture.openWorld(root.resolve(theme.id()), theme, AE);
      var site = open.site().root();
      var view = open.view();
      try {
        var session = (LanguageServerSession) open.site().lsp();
        awaitElement(session, "bay.sample");
        WorkspaceTestSupport.awaitLoaded(view);
        var inspector =
            edt(() -> {
              view.reveal("bay.sample");
              return find(view, ElementInspector.class);
            });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (edt(() -> numberField(inspector, "field-supports-0-depth")) == null) {
          assertTrue(System.nanoTime() < deadline, "The Inspector did not load the test piece.");
          Thread.sleep(25);
        }
        for (var size :
            List.of(new Dimension(1540, 460), new Dimension(420, 280), new Dimension(260, 280))) {
          var image = edt(() -> presentationScreenshot(inspector, size));
          ImageIO.write(
              image,
              "png",
              output
                  .resolve("inspector-presentation-" + size.width + "-" + theme.id() + ".png")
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

  private static BufferedImage presentationScreenshot(ElementInspector inspector, Dimension size) {
    var form = assertInstanceOf(JComponent.class, named(inspector, "memberForm"));
    assertRouteType(form);
    var number = numberField(form, "field-supports-0-depth");
    assertNotNull(number);
    var depth = number.input();
    assertEquals("3", depth.getText(), "The default is shown in the field.");
    var unit =
        assertInstanceOf(JLabel.class, depth.getClientProperty("JTextField.trailingComponent"));
    assertEquals("blocks", unit.getText());
    assertNull(
        named(form, "description-supports-0-depth"), "The description waits for hover or focus");
    var footer = assertInstanceOf(Prose.class, named(inspector, "inspectorSettingHelp"));
    return ReviewScreenshotTest.capture(
        inspector,
        size,
        () -> {
          KeyboardFocusManager.getCurrentKeyboardFocusManager()
              .redispatchEvent(
                  depth,
                  new FocusEvent(
                      depth,
                      FocusEvent.FOCUS_GAINED,
                      false,
                      null,
                      FocusEvent.Cause.TRAVERSAL_FORWARD));
          revealDepth(depth);
          assertEquals(new ShapeId("supports", 0, "depth"), inspector.currentAddress());
          // The footer shows the description with the default while the field has focus.
          String footerHelp = DEPTH_DESCRIPTION + " " + DEPTH_DEFAULT;
          assertEquals(footerHelp, footer.getText());
          assertEquals(footerHelp, footer.getToolTipText());
          assertEquals("Footing depth", depth.getAccessibleContext().getAccessibleName());
          String guidance = DEPTH_DESCRIPTION + "  " + DEPTH_DEFAULT;
          assertEquals(
              guidance + " Allowed range: 0 to 12.",
              depth
                  .getToolTipText()
                  .replace("<html>", "")
                  .replace("</html>", "")
                  .replace("<br>", " "));
          assertEquals(
              guidance + " Unit: blocks. Allowed range: 0 to 12.",
              depth.getAccessibleContext().getAccessibleDescription());
          assertReadable(footer, size.width == 260);
          assertNull(SwingUtilities.getAncestorOfClass(JViewport.class, footer));
          var footerBounds =
              SwingUtilities.convertRectangle(footer.getParent(), footer.getBounds(), inspector);
          assertTrue(
              new Rectangle(inspector.getSize()).contains(footerBounds),
              "The footer fits inside the Inspector.");
        });
  }

  private static void assertRouteType(JComponent form) {
    var choice = assertInstanceOf(DescribedMenu.class, named(form, "field-mode"));
    var selected = choice.combo().getSelectedItem();
    assertTrue(selected instanceof DescribedMenu.Option<?>, String.valueOf(selected));
    assertEquals("bridge", ((DescribedMenu.Option<?>) selected).value());
    assertEquals(List.of("At ground level", "In a tunnel", "On a bridge"), choiceLabels(choice));
  }

  private static void revealDepth(JTextField depth) {
    var viewport =
        assertInstanceOf(
            JViewport.class, SwingUtilities.getAncestorOfClass(JViewport.class, depth));
    var page = assertInstanceOf(JComponent.class, viewport.getView());
    var field = SwingUtilities.convertRectangle(depth, new Rectangle(depth.getSize()), page);
    assertTrue(depth.isVisible() && field.width > 0 && field.height > 0);
    page.scrollRectToVisible(field);
    assertTrue(viewport.getViewRect().contains(field), "The field fits in the viewport.");
  }

  private static void assertReadable(Prose prose, boolean wraps) {
    assertTrue(prose.isVisible() && prose.getWidth() > 0 && prose.getHeight() > 0, prose::getName);
    assertTrue(
        new Rectangle(prose.getParent().getSize()).contains(prose.getBounds()), prose::getName);
    var insets = prose.getInsets();
    int width = prose.getWidth() - insets.left - insets.right;
    var metrics = prose.getFontMetrics(prose.getFont());
    assertTrue(width > 0);
    if (wraps) {
      assertTrue(metrics.stringWidth(prose.getText()) > width, "The narrow note needs wrapping.");
      assertTrue(prose.getHeight() >= 2 * metrics.getHeight(), "The narrow note wraps.");
    }
    assertTrue(prose.getHeight() >= prose.getPreferredSize().height, "All lines fit.");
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

  /// Accept through Studio so the solved file and the world's binding table agree.
  private static void installTraceSolution(
      WorkspaceView view, LanguageServerSession session, Path site) throws Exception {
    var jobs = new JobClient(ServeChannel.over(session));
    var target = new Target("bay/piece.ae", new WorkspaceEdit.Position(0, 0), Optional.empty());
    var started = jobs.startForReview("fixture.test", "trace", target).get(60, TimeUnit.SECONDS);
    var job = started.started().job();
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(job, "fixture.test", started.binding()));
    awaitState(() -> view.unavailableReason("job.preview-result") == null, "the trace result", 30);
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals()).jobChoiceForTest(suggested -> Optional.of(job));
      view.run("job.preview-result");
    });
    awaitState(() -> view.unavailableReason("proposal.accept") == null, "the trace review", 30);
    SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
    awaitState(
        () ->
            Files.isRegularFile(site.resolve("bay/data/solved/sample.solution"))
                && !view.proposals().isOpen(),
        "the accepted trace",
        30);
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
