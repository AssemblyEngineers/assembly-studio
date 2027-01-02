package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises startup, loading cancellation and editing with Engine. The mounted workspace shows the
/// active loading state and keeps the user's caret and preview framing through review and undo.
class WorkspaceStartupAndReviewLiveTest {
  @TempDir Path temporary;
  private WorkspaceView view;
  private Path site;
  private DemoSite model;

  @BeforeEach
  void open() throws Exception {
    var fixture = EarthworksSite.copyAsBuiltTo(temporary.resolve("site"));
    site = fixture.site();
    model = EarthworksWorkspaceFixture.world(fixture);
    var preferences = fixture.preferences(temporary.resolve("state"));
    view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
  }

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  private static void texts(Component root, List<String> into) {
    if (root instanceof JLabel label && label.getText() != null) into.add(label.getText());
    if (root instanceof JTextComponent text && text.getText() != null) into.add(text.getText());
    if (root instanceof AbstractButton button && button.getText() != null)
      into.add(button.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) texts(child, into);
  }

  /// Whether a component and everything above it up to `root` is visible, as when `root` is shown.
  private static boolean visibleWithin(Component part, Component root) {
    for (var at = part; at != null; at = at.getParent()) {
      if (!at.isVisible()) return false;
      if (at == root) return true;
    }
    return false;
  }

  private List<String> allText() throws Exception {
    return edt(() -> {
      var found = new ArrayList<String>();
      texts(view, found);
      return found;
    });
  }

  private interface Condition {
    boolean ready() throws Exception;
  }

  private interface Message {
    String text() throws Exception;
  }

  private static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      Thread.sleep(10);
    }
  }

  @Test
  void anOrdinarySiteOpenNeverShowsTheEngineUpdatingBanner() throws Exception {
    var engine = model.lsp();
    var seen = new ArrayList<String>();
    var states = new LinkedHashSet<LanguageServer.State>();
    await(
        () -> {
          states.add(edt(engine::state));
          for (var text : allText())
            if (text.contains("is updating") || text.contains("Loading the site’s components"))
              seen.add(text);
          return edt(engine::state) == LanguageServer.State.READY
              || edt(engine::state) == LanguageServer.State.PAUSED;
        },
        () -> "The engine never became ready: " + states);
    assertEquals(List.of(), seen, "States seen during the start: " + states);
  }

  /// Where the caret sits in grade.ae, then an agent's turn changes the file and Keep decides it.
  @Test
  void keepingAnAgentsChangesLeavesTheCaretWhereItWas() throws Exception {
    var engine = engineWithGrade();
    var file = EarthworksWorkspaceFixture.WORLD_DESIGN;
    await(
        () ->
            edt(() ->
                engine.checkedWithChosenInputs()
                    && engine.designCurrent()
                    && !view.editorPanel().isBusy()
                    && proposals(view.proposals()).agentTurnUnavailableReason() == null),
        () -> "The design was not ready for the agent: " + engine.diagnostics());
    SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
    await(
        () ->
            edt(() ->
                file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()),
        () -> "grade.ae did not finish opening in the editor.");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().caret(12, 5));
    assertEquals(12, edt(() -> view.editorPanel().caretLine()));
    assertEquals(5, edt(() -> view.editorPanel().caretColumn()));

    var turn = edt(() -> view.proposals().prepareAgentTurn()).get(30, TimeUnit.SECONDS);
    String original = Files.readString(site.resolve(file), StandardCharsets.UTF_8);
    var changed = original.replace("[10, -56, 10]", "[11, -56, 10]");
    Files.writeString(site.resolve(file), changed, StandardCharsets.UTF_8);
    edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(30, TimeUnit.SECONDS);
    await(
        () -> edt(() -> proposals(view.proposals()).pane().showingAgent()),
        () -> "The agent's changes never opened for review.");

    await(
        () ->
            edt(() ->
                model.lsp().designCurrent()
                    && !view.editorPanel().isBusy()
                    && view.editorPanel().openDesignText(file).filter(changed::equals).isPresent()
                    && !proposals(view.proposals()).busy()
                    && view.unavailableReason("proposal.accept") == null),
        () ->
            "Keep is unavailable or the editor has not reloaded: "
                + edt(() -> view.unavailableReason("proposal.accept")));
    var messages = new LinkedHashSet<String>();
    SwingUtilities.invokeAndWait(() -> {
      view.onStateChanged(() -> messages.add(view.statusBar().message()));
      assertNull(view.unavailableReason("proposal.accept"));
      view.run("proposal.accept");
    });
    await(
        () ->
            edt(() ->
                !view.proposals().isOpen()
                    && !proposals(view.proposals()).busy()
                    && !view.editorPanel().isBusy()),
        () -> "Keep did not finish: " + edt(() -> messages.toString()) + " " + allText());
    assertEquals(file, edt(() -> view.editorPanel().currentFile()));
    assertEquals(12, edt(() -> view.editorPanel().caretLine()), "line after Keep");
    assertEquals(5, edt(() -> view.editorPanel().caretColumn()), "column after Keep");
  }

  /// While the site opens and the preview is hidden, the status bar carries the loading sentence
  /// and the way to stop it, and stopping it leaves the sentence the preview would show.
  @Test
  void theStatusBarVariantOfLoadingHasCancelLoadingThatWorks() throws Exception {
    var cancel = new AtomicReference<AbstractButton>();
    await(
        () ->
            edt(() -> {
              var found = ExtensionUiFixture.named(view.statusBar(), "statusCancelLoading");
              if (found instanceof AbstractButton button
                  && visibleWithin(button, view.statusBar())) {
                cancel.set(button);
                return true;
              }
              return false;
            }),
        () -> "The status bar never offered Cancel loading: " + allText());
    assertEquals("Cancel loading", cancel.get().getText());
    assertEquals("scene.cancel-loading", cancel.get().getClientProperty("studio.actionId"));
    // In the same turn as the click, before the scene can begin another load.
    var cancelled = new AtomicReference<List<String>>();
    SwingUtilities.invokeAndWait(() -> {
      cancel.get().doClick();
      assertFalse(
          visibleWithin(cancel.get(), view.statusBar()), "Cancel loading goes once loading ends");
      var found = new ArrayList<String>();
      texts(view, found);
      cancelled.set(found);
    });
    assertTrue(
        cancelled.get().stream()
            .anyMatch(t ->
                t.equals("World not loaded. Design cells still show.")
                    || t.equals("World partly loaded. Design cells still show.")),
        "Cancelling did not say what it left: " + cancelled.get());
  }

  private static String selector(Path directory) throws Exception {
    try (var entries = Files.list(directory)) {
      return entries
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .findFirst()
          .orElseThrow()
          .substring(0, 12);
    }
  }

  /// The engine is up with the fixture's files chosen and `grade` published, and grade.ae is open.
  private LanguageServerSession engineWithGrade() throws Exception {
    var engine = (LanguageServerSession) model.lsp();
    WorkspaceTestSupport.awaitLoaded(view);
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().open(EarthworksWorkspaceFixture.WORLD_DESIGN, 1, 1));
    await(
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED,
        () -> "The engine never became ready: " + engine.state());
    engine
        .setContext(
            LanguageContext.Change.select(selector(site.resolve(".ae-world/snapshots"))),
            LanguageContext.Change.select(selector(site.resolve(".ae-world/registry"))))
        .get(60, TimeUnit.SECONDS);
    await(
        () -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade")),
        () -> "The engine did not publish grade: " + engine.state() + " " + engine.diagnostics());
    return engine;
  }

  private void editGrade(String from, String to) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int at = source.getText().indexOf(from);
      assertTrue(at >= 0, from);
      source.replaceRange(to, at, at + from.length());
      view.reveal("bay.grade");
    });
  }

  private static double[] pixel(WorkspaceView view) throws Exception {
    return edt(() -> {
      var slice = view.view3dPane().sliceView();
      var at = slice.placementPixel(5, -61, slice.sectionZ());
      return new double[] {at[0], at[1], slice.cellSize(), slice.zoom()};
    });
  }

  /// Solve, accept the solve and undo it, as the builder does with Side showing: the view is the
  /// one the builder left.
  @Test
  void undoingAnAcceptedSolveKeepsSideFramedAsItWas() throws Exception {
    var engine = engineWithGrade();
    editGrade("[10, -56, 10]", "[11, -56, 10]");
    await(
        () -> engine.diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed()),
        () -> "The engine did not report the edit: " + engine.diagnostics());
    SwingUtilities.invokeAndWait(() -> {
      view.view3dPane().setMode(ViewMode.ELEVATION);
      view.view3dPane().setSize(900, 600);
      view.reveal("bay.grade");
    });
    await(
        () ->
            edt(() ->
                "Needs solve".equals(text(view.elementInspector(), "earthworks-solve-state"))),
        () ->
            "Inspector solve state: "
                + edt(() -> text(view.elementInspector(), "earthworks-solve-state")));
    // The builder zooms in on the area: a framing no fit would produce.
    SwingUtilities.invokeAndWait(() -> {
      var slice = view.view3dPane().sliceView();
      slice.setSize(900, 600);
      slice.zoomAt(2.5, 300, 200);
    });
    var before = pixel(view);

    String solve = "extension.earthworks.action.solve";
    await(
        () -> edt(() -> view.unavailableReason(solve) == null),
        () -> edt(() -> view.unavailableReason(solve)));
    SwingUtilities.invokeAndWait(() -> view.run(solve));
    SolvePreviewSteps.start(view);
    await(
        () ->
            edt(() ->
                model.lsp().designCurrent()
                    && !proposals(view.proposals()).busy()
                    && view.unavailableReason("proposal.accept") == null),
        () ->
            "The solve never opened for review: "
                + edt(() -> view.unavailableReason("proposal.accept")));
    assertFileNamesWrapOnlyAtSeparators();
    SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
    await(
        () -> edt(() -> view.unavailableReason("proposal.undo-accept") == null),
        () ->
            "The solve was not accepted: "
                + edt(() -> view.unavailableReason("proposal.undo-accept")));
    SwingUtilities.invokeAndWait(() -> view.run("proposal.undo-accept"));
    await(
        () -> edt(() -> view.statusBar().message().startsWith("Solve undone")),
        () -> "The solve was not undone: " + edt(() -> view.statusBar().message()));
    // Let the engine check the restored files, as the live app does before it draws again.
    await(() -> !engine.checkingDesign(), () -> "The engine kept checking.");
    Thread.sleep(500);
    var after = pixel(view);
    assertArrayEquals(before, after, 0.5, "Side kept the builder's framing across the solve");
  }

  private static void collect(Component root, List<JTextComponent> into) {
    if (root instanceof JTextComponent text) into.add(text);
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, into);
  }

  private static void settle(Component root) {
    root.doLayout();
    if (root instanceof Container container)
      for (var child : container.getComponents()) settle(child);
  }

  /// The files a solve would write, listed in a narrow Review: a name breaks after a separator,
  /// never inside a word.
  private void assertFileNamesWrapOnlyAtSeparators() throws Exception {
    var wrapped = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      var pane = proposals(view.proposals()).pane();
      pane.component().setSize(300, 800);
      for (int pass = 0; pass < 6; pass++) settle(pane.component());
      var texts = new ArrayList<JTextComponent>();
      collect(pane.component(), texts);
      for (var text : texts) {
        var name = text.getText();
        if (!name.matches("[\\w./-]*[/.][\\w./-]*")) continue;
        try {
          var lines = new ArrayList<String>();
          var line = new StringBuilder();
          double y = Double.NaN;
          for (int i = 0; i < name.length(); i++) {
            double at = text.modelToView2D(i).getY();
            if (!Double.isNaN(y) && at != y) {
              lines.add(line.toString());
              line.setLength(0);
            }
            y = at;
            line.append(name.charAt(i));
          }
          lines.add(line.toString());
          for (int i = 0; i < lines.size() - 1; i++)
            if (" /-_.:,;=".indexOf(lines.get(i).charAt(lines.get(i).length() - 1)) < 0)
              wrapped.add(lines.toString());
          wrapped.add("checked " + name);
        } catch (BadLocationException e) {
          throw new AssertionError(e);
        }
      }
    });
    assertTrue(
        wrapped.stream().anyMatch(l -> l.startsWith("checked bay/data/solved/")),
        "The solve's file names were not listed: " + wrapped);
    assertEquals(
        List.of(),
        wrapped.stream().filter(l -> !l.startsWith("checked ")).toList(),
        "A name broke inside a word");
  }

  private static String text(Component view, String name) {
    return switch (ExtensionUiFixture.named(view, name)) {
      case JTextComponent text -> text.getText();
      case JLabel label -> label.getText();
      case null, default -> "";
    };
  }
}
