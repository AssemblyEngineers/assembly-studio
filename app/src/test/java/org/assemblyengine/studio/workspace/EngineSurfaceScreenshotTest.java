package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.engine.ServerStatus;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class EngineSurfaceScreenshotTest {
  private static final String ACTION = "studio.actionId";
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
  @TempDir Path site;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void engineFramesUseTheRegisteredActionsAndKeepTheReadyAnchorQuiet(Theme theme) throws Exception {
    Files.createDirectories(OUT);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var actions = new RecordingActions();
      var status = new ServerStatus(actions);
      var inputs =
          new ServerStatus.Inputs(
              "example-engine",
              "/tools/example-engine/ae",
              "Whole site · File modified 8 Mar 2026, 15:20",
              "a".repeat(64),
              "b".repeat(64),
              Path.of("/tools/example-assets.zip"),
              "3 elements, no findings",
              4);
      var exit =
          new LanguageServer.Exit(
              "/tools/example-engine/ae serve",
              "/sites/example",
              9,
              List.of("engine output without rewriting"));
      for (var state : ServerStatus.State.values()) {
        if (state == ServerStatus.State.DEMO) continue;
        status.update(state);
        var content =
            EngineTestHooks.content(status, state, inputs, "station.ae", exit, "example", false);
        assertEngineActions(status, state, content, actions);
        if (state == ServerStatus.State.READY) assertReadyDetails(content, inputs);
        var frame = engineFrame(status, content);
        screenshot(frame, "engine-" + state.name().toLowerCase(Locale.ROOT) + "-" + theme.id());
      }
      var output = ServerStatus.output(exit);
      output.setSize(output.getPreferredSize());
      var exactOutput = (JTextArea) named(output, "engineOutput");
      assertEquals(String.join("\n", exit.stderr()), exactOutput.getText());
      screenshot(output, "engine-output-" + theme.id());
    });
  }

  private static void assertEngineActions(
      ServerStatus status, ServerStatus.State state, JComponent content, RecordingActions actions) {
    assertNotNull(status.control().getIcon(), state.name());
    assertTrue(status.control().isFocusable(), state.name());
    assertEquals(EngineTestHooks.label(state), status.control().getText(), state.name());
    if (state == ServerStatus.State.READY) {
      assertEquals("", status.control().getText(), "The ready anchor needs only its icon");
      assertEquals("Engine details", status.control().getAccessibleContext().getAccessibleName());
    }
    int firstAction = actions.ran.size();
    status.control().doClick(0);
    assertEquals(List.of("engine.details"), actions.ran.subList(firstAction, actions.ran.size()));

    int firstDetailAction = actions.ran.size();
    visitButtons(
        content,
        button -> {
          var id = button.getClientProperty(ACTION);
          if (List.of(
                  "engine.output",
                  "engine.settings",
                  "language.restart",
                  "language.disconnect",
                  "engine.keep-waiting")
              .contains(id))
            assertEquals(Actions.get((String) id).name(), button.getText(), state.name());
          button.doClick(0);
        });
    assertEquals(
        expectedDetailActions(state),
        actions.ran.subList(firstDetailAction, actions.ran.size()),
        state.name());
  }

  private static List<String> expectedDetailActions(ServerStatus.State state) {
    return switch (state) {
      case READY ->
          List.of(
              "language.choose-engine",
              "engine.change-snapshot",
              "engine.change-block-list",
              "scene.choose-assets",
              "language.restart",
              "language.disconnect",
              "engine.settings");
      case STARTING, CHECKING -> List.of("language.disconnect", "engine.settings");
      case SLOW_START -> List.of("engine.keep-waiting", "language.disconnect");
      case STOPPED -> List.of("engine.output", "engine.settings", "language.restart");
      case NO_ENGINE -> List.of("language.choose-engine");
      case UNTRUSTED -> List.of("language.trust");
      case DEMO -> throw new AssertionError("Demo has no engine details");
    };
  }

  private static void assertReadyDetails(JComponent content, ServerStatus.Inputs inputs) {
    assertNotNull(labelWithTooltip(content, inputs.executable()));
    assertNotNull(labelWithTooltip(content, inputs.snapshot()));
    assertNotNull(labelWithTooltip(content, inputs.blockList()));
    assertNotNull(labelWithTooltip(content, inputs.archive().toString()));
  }

  private static JPanel engineFrame(ServerStatus status, JComponent content) {
    var popup = new Popover("engine-popover-width", content);
    var bar = new StatusBar();
    bar.setEngine(status.control());
    bar.right("Ln 3, Col 2");
    var frame = new JPanel(new BorderLayout());
    StudioTheme.bg(frame, "surface-base");
    frame.add(popup, BorderLayout.CENTER);
    frame.add(bar, BorderLayout.SOUTH);
    frame.setSize(frame.getPreferredSize());
    return frame;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aRealSaveKeepsTheModifiedTabMarkUntilItsWriteCompletes(Theme theme) throws Exception {
    Files.createDirectories(OUT);
    Files.writeString(site.resolve("site.ae"), "language = 1\n");
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var root = DemoSite.openLocal(site);
      var runs = new org.assemblyengine.studio.cli.MutationRuns();
      view[0] =
          WorkspaceView.of(root)
              .changeTheme(ignored -> {})
              .mutationRuns(runs)
              .engine(WorkspaceEngine.none())
              .build();
    });
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      var completed = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        var editor = view[0].editorPanel();
        EditorTestHooks.saveDelivery(editor, completed::add);
        WorkspaceTestSupport.component(editor, RSyntaxTextArea.class)
            .setText("language = 1\n# Draft\n");
        view[0].run("file.save");
        var spinner = named(editor, "savingDesignFile");
        assertNotNull(spinner);
        assertTrue(spinner.isVisible());
        assertTrue(editor.currentDirty());
        editor.setSize(640, 210);
        screenshot(editor, "engine-saving-" + theme.id());
      });
      var deliver = completed.poll(10, TimeUnit.SECONDS);
      assertNotNull(deliver);
      SwingUtilities.invokeAndWait(() -> {
        deliver.run();
        var editor = view[0].editorPanel();
        assertFalse(named(editor, "savingDesignFile").isVisible());
        assertFalse(editor.currentDirty());
        assertEquals("", view[0].statusBar().message());
      });
      assertEquals("language = 1\n# Draft\n", Files.readString(site.resolve("site.ae")));
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void statusOrdersWorkBeforeFindingsAndKeepsTheEngineAfterTheCaret(Theme theme) throws Exception {
    Files.createDirectories(OUT);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var bar = new StatusBar();
      var task = Ui.small("2 tasks running", "text-secondary");
      var agent = Ui.small("Agent needs permission", "text-secondary");
      var findings = Ui.small("1 error", "danger-text");
      var engine = new ServerStatus(new RecordingActions());
      engine.update(ServerStatus.State.READY);
      bar.previewHidden(true);
      bar.siteOpening("Loading the world: 75%", 3, 4);
      bar.setTasks(task);
      bar.setAgent(agent);
      bar.setFindings(findings);
      bar.setEngine(engine.control());
      bar.right("Ln 3, Col 2");
      bar.setSize(960, bar.getPreferredSize().height);
      layout(bar);
      var origin = SwingUtilities.convertPoint(task, 0, 0, bar).x;
      assertTrue(origin > 3 * StudioTheme.px("space-32"));
      var before = origin;
      for (var next : List.of(agent, findings, engine.control())) {
        var x = SwingUtilities.convertPoint(next, 0, 0, bar).x;
        assertTrue(x > before);
        before = x;
      }
      screenshot(bar, "status-loading-hidden-" + theme.id());
      bar.siteOpening(null, 0, 0);
      layout(bar);
      assertEquals(StudioTheme.px("space-12"), SwingUtilities.convertPoint(task, 0, 0, bar).x);
      String work = "Checking the design. ".repeat(10).stripTrailing();
      bar.progress(work);
      layout(bar);
      var message = labelWithTooltip(bar, work);
      assertNotNull(message);
      assertTrue(message.getWidth() < message.getPreferredSize().width);
      var reading = SwingUtilities.convertRectangle(message.getParent(), message.getBounds(), bar);
      var details = SwingUtilities.convertPoint(engine.control(), 0, 0, bar);
      assertTrue(reading.x + reading.width < details.x);
      screenshot(bar, "status-working-" + theme.id());
      bar.progress(null);
      assertEquals("", message.getText());
      assertNull(message.getToolTipText());
      bar.message(
          "earthwork_1 added. Undo with Command Z.", "edit.undo-workspace-edit", "Undo", () -> {});
      screenshot(bar, "status-undo-" + theme.id());
    });
  }

  private static void screenshot(JComponent component, String name) {
    layout(component);
    var image =
        new BufferedImage(component.getWidth(), component.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      component.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      assertTrue(ImageIO.write(image, "png", OUT.resolve(name + ".png").toFile()));
    } catch (java.io.IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private static void layout(Container component) {
    component.doLayout();
    for (var child : component.getComponents())
      if (child instanceof Container parent) layout(parent);
  }

  private static Component named(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static JLabel labelWithTooltip(Component root, String tooltip) {
    if (root instanceof JLabel label && tooltip.equals(label.getToolTipText())) return label;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) {
        var found = labelWithTooltip(child, tooltip);
        if (found != null) return found;
      }
    return null;
  }

  private static void visitButtons(Component root, java.util.function.Consumer<JButton> visit) {
    if (root instanceof JButton button && button.getClientProperty(ACTION) != null)
      visit.accept(button);
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) visitButtons(child, visit);
  }

  private static final class RecordingActions implements ActionContext {
    final List<String> ran = new ArrayList<>();

    @Override
    public void run(String id) {
      ran.add(id);
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
