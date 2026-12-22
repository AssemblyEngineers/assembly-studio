package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Where the keyboard is as the solve preview opens and closes, in a window with native focus. The
/// keys are dispatched to whatever has it, as the builder's would be.
class SolvePreviewWindowTest {
  @TempDir Path temporary;
  private WorkspaceView view;
  private JFrame frame;
  private Component source;
  private final AtomicInteger runs = new AtomicInteger();

  @BeforeEach
  void open() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var open = ExtensionUiFixture.open(temporary, Theme.DARK);
    view = open.view();
    ScriptedSolveEngine.connect(open.site().lsp(), open.site().root(), temporary);
    edt(() -> {
      var review = proposals(view.proposals());
      review.noticeForTest(text -> {});
      review.confirmationForTest((plan, unsaved) -> true);
      review.staleSolveForTest(invocation -> {
        runs.incrementAndGet();
        return nothingPending();
      });
      frame = new JFrame("Solve preview keys");
      frame.setContentPane(view);
      frame.setSize(1440, 900);
      frame.setVisible(true);
      frame.toFront();
      view.editorPanel().open(Path.of("piece.ae"), 1, 1);
      return null;
    });
    until(
        "open the design file", () -> ExtensionUiFixture.currentEditor(view.editorPanel()) != null);
    source = edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
    until(
        "focus the source",
        () -> {
          source.requestFocusInWindow();
          return focused() == source;
        });
    until("offer the solve", () -> view.unavailableReason("solve.out-of-date") == null);
  }

  @AfterEach
  void close() throws Exception {
    if (view == null) return;
    edt(() -> {
      view.dispose();
      if (frame != null) frame.dispose();
      return null;
    });
  }

  // Plants: a preview that never takes the keys; one that leaves them nowhere, or on the toolbar,
  // once it closes; one that remembers the palette's own field as where they were.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theKeysGoToThePreviewAndBackToWhereTheyWere(boolean fromPalette) throws Exception {
    for (int key : new int[] {KeyEvent.VK_ESCAPE, KeyEvent.VK_ENTER}) {
      if (fromPalette) chooseFromPalette("solve.out-of-date");
      else
        edt(() -> {
          view.run("solve.out-of-date");
          return null;
        });
      until("give the preview the keys", this::previewHasKeys);
      edt(() -> {
        type(focused(), key);
        return null;
      });
      until("close the preview", () -> SolvePreviewSteps.showing(view).isEmpty());
      until("give the source the keys again", () -> focused() == source);
      if (key == KeyEvent.VK_ESCAPE) assertEquals(0, runs.get(), "Esc runs nothing");
    }
    until("run once", () -> runs.get() == 1);
  }

  // Plant: a module's preview that takes the keys from somebody who typed on while the engine
  // answered, so that their Enter starts the solve.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aKeyTypedBeforeAModulesPreviewOpensKeepsTheKeys(boolean typed) throws Exception {
    var job =
        edt(() -> {
          var owned =
              view.extensionSession()
                  .loadedModules()
                  .getFirst()
                  .context()
                  .jobs()
                  .start(
                      new Jobs.Request(
                          "link", Map.of("path", "piece.ae", "line", "0", "character", "0")));
          // Typed in the same event as the request, so before the engine can have answered.
          if (typed) type(source, KeyEvent.VK_RIGHT);
          return owned;
        });
    until("show the preview", () -> SolvePreviewSteps.showing(view).isPresent());
    // Whatever takes the keys does so in an event of its own.
    SwingUtilities.invokeAndWait(() -> {});
    if (!typed) {
      until("give the preview the keys", this::previewHasKeys);
      return;
    }
    Thread.sleep(200);
    edt(() -> {
      assertSame(source, focused(), "the keys stay where the builder is typing");
      type(source, KeyEvent.VK_ENTER);
      assertTrue(SolvePreviewSteps.showing(view).isPresent(), "Enter is not for the preview");
      assertEquals("pending", job.current().state());
      var cancel =
          (JButton)
              SolvePreviewSteps.find(
                  SolvePreviewSteps.showing(view).orElseThrow(), "solvePreviewCancel");
      assertTrue(cancel.isFocusable() && cancel.isEnabled());
      cancel.doClick();
      assertEquals("cancelled", job.current().state());
      return null;
    });
  }

  private boolean previewHasKeys() {
    var card = SolvePreviewSteps.showing(view).orElse(null);
    var owner = focused();
    return card != null && owner != null && SwingUtilities.isDescendingFrom(owner, card);
  }

  private static Component focused() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private static void type(Component target, int key) {
    char value = key == KeyEvent.VK_ENTER ? '\n' : KeyEvent.CHAR_UNDEFINED;
    for (int id : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
      target.dispatchEvent(new KeyEvent(target, id, System.currentTimeMillis(), 0, key, value));
  }

  private void chooseFromPalette(String action) throws Exception {
    edt(() -> {
      view.run("app.palette");
      return null;
    });
    until(
        "focus the palette's field", () -> paletteSearch() != null && paletteSearch() == focused());
    edt(() -> {
      paletteSearch().setText(action);
      type(paletteSearch(), KeyEvent.VK_ENTER);
      return null;
    });
    until("close the palette", () -> paletteSearch() == null);
  }

  private static JTextComponent paletteSearch() {
    for (var window : Window.getWindows()) {
      if (!window.isShowing()) continue;
      if (find(window, "commandPaletteSearch") instanceof JTextComponent search) return search;
    }
    return null;
  }

  private static JComponent find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (child instanceof JComponent component) {
        if (name.equals(component.getName())) return component;
      }
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static StaleSolveEvents.Outcome nothingPending() {
    try (InputStream in =
        SolvePreviewWindowTest.class.getResourceAsStream(
            "/contracts/solve-stale/nothing-pending.jsonl")) {
      return StaleSolveEvents.parse(
          new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8), 0);
    } catch (java.io.IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (!edt(condition)) {
      assertTrue(
          System.nanoTime() < deadline,
          () -> "Timed out waiting to " + what + ". The keys are on " + describeFocus());
      Thread.sleep(20);
    }
  }

  private static String describeFocus() {
    var owner = focused();
    return owner == null ? "nothing" : owner.getClass().getName() + " " + owner.getName();
  }
}
