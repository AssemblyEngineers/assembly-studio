package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SolvePreviewSteps.send;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import javax.swing.JLayeredPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

  // Plant: the repeats of the Enter that chose the command in the palette start the solve before
  // the card has been read.
  @Test
  void anEnterHeldSinceThePaletteDoesNotStartTheSolve() throws Exception {
    edt(() -> {
      view.run("app.palette");
      return null;
    });
    until(
        "focus the palette's field", () -> paletteSearch() != null && paletteSearch() == focused());
    edt(() -> {
      paletteSearch().setText("solve.out-of-date");
      send(paletteSearch(), KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER);
      return null;
    });
    until("give the preview the keys", this::previewHasKeys);
    edt(() -> {
      send(focused(), KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER);
      assertTrue(SolvePreviewSteps.showing(view).isPresent(), "a repeat is not an answer");
      send(focused(), KeyEvent.KEY_RELEASED, KeyEvent.VK_ENTER);
      type(focused(), KeyEvent.VK_ENTER);
      return null;
    });
    until("run once", () -> runs.get() == 1);
  }

  // Plant: a Space still down as the card focuses Solve arms the button with its repeat and presses
  // it on release.
  @Test
  void aSpaceHeldSinceBeforeTheCardDoesNotStartTheSolve() throws Exception {
    edt(() -> {
      send(source, KeyEvent.KEY_PRESSED, KeyEvent.VK_SPACE);
      view.run("solve.out-of-date");
      return null;
    });
    until("give the preview the keys", this::previewHasKeys);
    edt(() -> {
      send(focused(), KeyEvent.KEY_PRESSED, KeyEvent.VK_SPACE);
      send(focused(), KeyEvent.KEY_RELEASED, KeyEvent.VK_SPACE);
      assertTrue(SolvePreviewSteps.showing(view).isPresent(), "the held Space answers nothing");
      type(focused(), KeyEvent.VK_SPACE);
      return null;
    });
    until("run once", () -> runs.get() == 1);
  }

  // Plant: the card gives the keys back on closing although the builder had taken them elsewhere.
  @Test
  void keysMovedElsewhereStayThereAsTheCardCloses() throws Exception {
    var elsewhere = addField();
    edt(() -> {
      view.run("solve.out-of-date");
      return null;
    });
    until("give the preview the keys", this::previewHasKeys);
    focus(elsewhere);
    edt(() -> {
      cardCancel().doClick();
      return null;
    });
    // Whatever takes the keys does so in an event of its own.
    Thread.sleep(200);
    assertSame(elsewhere, edt(SolvePreviewWindowTest::focused));
  }

  // Plants: a card that opened without the keys and can't be reached by any of them; one that
  // returns them, once asked for again, to where they were long before.
  @Test
  void askingAgainGivesTheWaitingCardTheKeys() throws Exception {
    var elsewhere = addField();
    var job = typedBeforeItsCard();
    edt(() -> {
      view.run("solve.out-of-date");
      assertEquals(SolveCommands.WAITING, view.statusBar().message());
      return null;
    });
    until("give the preview the keys on the command", this::previewHasKeys);

    focus(elsewhere);
    edt(() -> {
      assertThrows(RuntimeException.class, this::startModuleSolve);
      return null;
    });
    until("give the preview the keys on the module", this::previewHasKeys);
    edt(() -> {
      type(focused(), KeyEvent.VK_ESCAPE);
      assertEquals("cancelled", job.current().state());
      return null;
    });
    // Hiding the card passes the keys on for a moment, so look once they have settled.
    Thread.sleep(200);
    assertSame(elsewhere, edt(SolvePreviewWindowTest::focused));
  }

  // Plant: Cancel solve is unavailable while the only solve is the one that waits.
  @Test
  void cancelSolveTakesTheWaitingCardDown() throws Exception {
    var job = typedBeforeItsCard();
    assertNull(edt(() -> view.unavailableReason("solve.cancel")));
    chooseFromPalette("solve.cancel");
    until("close the preview", () -> SolvePreviewSteps.showing(view).isEmpty());
    assertEquals("cancelled", edt(() -> job.current().state()));

    edt(() -> {
      view.run("solve.out-of-date");
      return null;
    });
    until("give the preview the keys", this::previewHasKeys);
    // Opened from the card, the palette would give the keys back to what is about to go.
    chooseFromPalette("solve.cancel");
    until("close the preview", () -> SolvePreviewSteps.showing(view).isEmpty());
    Thread.sleep(200);
    assertSame(source, edt(SolvePreviewWindowTest::focused));
    assertEquals(0, runs.get());
  }

  /// Asks for a module's solve and types on before its card can open, which leaves the keys in the
  /// source.
  private Jobs.OwnedJob typedBeforeItsCard() throws Exception {
    var job =
        edt(() -> {
          var owned = startModuleSolve();
          type(source, KeyEvent.VK_RIGHT);
          return owned;
        });
    until("show the preview", () -> SolvePreviewSteps.showing(view).isPresent());
    Thread.sleep(200);
    assertSame(source, edt(SolvePreviewWindowTest::focused));
    return job;
  }

  private Jobs.OwnedJob startModuleSolve() {
    return view.extensionSession()
        .loadedModules()
        .getFirst()
        .context()
        .jobs()
        .start(new Jobs.Request("link", Map.of("path", "piece.ae", "line", "0", "character", "0")));
  }

  private JButton cardCancel() {
    return (JButton)
        SolvePreviewSteps.find(SolvePreviewSteps.showing(view).orElseThrow(), "solvePreviewCancel");
  }

  private JTextField addField() throws Exception {
    return edt(() -> {
      var field = new JTextField();
      field.setBounds(0, 0, 80, 24);
      frame.getLayeredPane().add(field, JLayeredPane.PALETTE_LAYER);
      return field;
    });
  }

  private void focus(Component target) throws Exception {
    until(
        "move the keys",
        () -> {
          target.requestFocusInWindow();
          return focused() == target;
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
    send(target, KeyEvent.KEY_PRESSED, key);
    send(target, KeyEvent.KEY_RELEASED, key);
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
