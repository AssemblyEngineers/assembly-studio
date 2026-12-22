package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SolvePreviewSteps.command;
import static org.assemblyengine.studio.workspace.SolvePreviewSteps.find;
import static org.assemblyengine.studio.workspace.SolvePreviewSteps.labels;
import static org.assemblyengine.studio.workspace.SolvePreviewSteps.press;
import static org.assemblyengine.studio.workspace.SolvePreviewSteps.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.CommandBlock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// What the solve preview lists and shows, what its keys do, and when it starts nothing.
class SolvePreviewTest {
  private static final String SHOWN = "ae --json solve --stale --snapshot 6eb8a0c9f7f4";

  private final List<LanguageServer.Diagnostic> findings = new ArrayList<>();
  private final AtomicReference<SolveContent> content = new AtomicReference<>();
  private final List<String> answers = new ArrayList<>();
  private boolean skipped;
  private LanguageServer.State engine = LanguageServer.State.READY;
  private Runnable engineChanged;
  private SolvePreview preview;

  @BeforeEach
  void open() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      preview =
          new SolvePreview(
              new JPanel(),
              () -> skipped,
              listener -> {
                engineChanged = listener;
                return () -> engineChanged = null;
              },
              () -> {});
      preview.setSize(1440, 900);
    });
  }

  @AfterEach
  void dispose() throws Exception {
    SwingUtilities.invokeAndWait(() -> preview.dispose());
  }

  // Plant: Shift on the way to a capital, or the modifier of a shortcut, counts as typing on and
  // the card never takes the keys.
  @Test
  void aModifierAloneIsNotTyping() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var typed = preview.typing();
      for (int key :
          new int[] {
            KeyEvent.VK_SHIFT,
            KeyEvent.VK_CONTROL,
            KeyEvent.VK_ALT,
            KeyEvent.VK_META,
            KeyEvent.VK_ALT_GRAPH,
            KeyEvent.VK_CAPS_LOCK
          }) send(new JPanel(), KeyEvent.KEY_PRESSED, key);
      assertFalse(typed.getAsBoolean());
      send(new JPanel(), KeyEvent.KEY_PRESSED, KeyEvent.VK_A);
      assertTrue(typed.getAsBoolean());
    });
  }

  // Plant: a closed window's preview stays registered with the focus manager for good.
  @Test
  void disposingStopsWatchingTheKeys() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var typed = preview.typing();
      preview.dispose();
      send(new JPanel(), KeyEvent.KEY_PRESSED, KeyEvent.VK_A);
      assertFalse(typed.getAsBoolean());
    });
  }

  // Plant: the repeats of the Enter or Space that asked for the solve press the card before it has
  // been read.
  @ParameterizedTest
  @ValueSource(ints = {KeyEvent.VK_ENTER, KeyEvent.VK_SPACE})
  void aKeyDownSinceBeforeTheCardOpenedDoesNotReachItUntilReleased(int key) throws Exception {
    var reached = new ArrayList<Integer>();
    KeyEventDispatcher after =
        event -> {
          if (event.getID() == KeyEvent.KEY_PRESSED) reached.add(event.getKeyCode());
          return false;
        };
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    try {
      SwingUtilities.invokeAndWait(() -> {
        // Registered after the preview's, so it sees what the preview lets through.
        keys.addKeyEventDispatcher(after);
        content.set(SolveContent.outOfDate(language(), SHOWN, null));
        var source = new JPanel();
        send(source, KeyEvent.KEY_PRESSED, key);
        ask();
        var solve = find(card(), "solvePreviewStart");
        reached.clear();
        send(solve, KeyEvent.KEY_PRESSED, key);
        assertEquals(List.of(), reached, "a repeat is kept from the card");
        send(source, KeyEvent.KEY_PRESSED, key);
        assertEquals(List.of(key), reached, "and reaches everything else");
        send(solve, KeyEvent.KEY_RELEASED, key);
        reached.clear();
        send(solve, KeyEvent.KEY_PRESSED, key);
        assertEquals(List.of(key), reached, "a new press answers the card");
      });
    } finally {
      keys.removeKeyEventDispatcher(after);
    }
  }

  // Plants: listing only the engine's direct findings hides bridge, which the run solves after
  // trunk; a second finding of one element lists it twice or gives the weaker reason.
  @Test
  void listsEachWaitingElementOnceWithItsReasonAndTheExactCommand() throws Exception {
    findings.add(finding("bridge", "AE3003", "dependency", "pending"));
    findings.add(finding("trunk", "AE3005", "stale", "pending"));
    findings.add(finding("cut", "AE3005", "absent", "pending"));
    findings.add(finding("trunk", "AE3003", "dependency", "pending"));
    findings.add(finding("wall", "AE5001", "unlisted_block", "error"));
    SwingUtilities.invokeAndWait(() -> {
      content.set(SolveContent.outOfDate(language(), SHOWN, null));
      var dismiss = ask();
      assertNotNull(dismiss);
      preview.doLayout();
      var card = card();
      assertEquals(List.of("bridge", "trunk", "cut"), labels(card, "solvePreviewElement"));
      assertEquals(
          List.of("Waiting for another solve", "Changed since the last solve", "Needs solve"),
          labels(card, "solvePreviewElementReason"));
      assertEquals(SHOWN, command(card));
      assertTrue(find(card, "solveCommandPreview").getParent().getParent().isVisible());
      var note = ((JTextComponent) find(card, "solvePreviewNote")).getText();
      assertTrue(note.contains("The engine decides the solve order."), note);
      assertTrue(note.contains("Waiting elements"), note);
      assertTrue(card.getWidth() > 0 && card.getHeight() > 0, card.getBounds().toString());
      assertTrue(preview.getBounds().contains(card.getBounds()), card.getBounds().toString());
    });
    assertEquals(List.of(), answers, "showing the preview starts nothing");
  }

  @Test
  void enterStartsOnceAndEscClosesWithoutStarting() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(SolveContent.outOfDate(language(), SHOWN, null));
      ask();
      press(card(), KeyEvent.VK_ENTER);
      assertFalse(preview.waiting());
      assertTrue(SolvePreviewSteps.showing(preview).isEmpty());
      assertNull(engineChanged, "a closed preview stops following the engine");
      ask();
      press(card(), KeyEvent.VK_ESCAPE);
      assertFalse(preview.waiting());
    });
    assertEquals(List.of("start", "cancel"), answers);
  }

  // Plant: Enter runs a command the builder has not seen after the site changed under the preview.
  @Test
  void aChangeIsShownBeforeEnterRunsIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(SolveContent.outOfDate(language(), SHOWN, null));
      ask();
      content.set(SolveContent.outOfDate(language(), SHOWN + "a", null));
      press(card(), KeyEvent.VK_ENTER);
      assertEquals(SHOWN + "a", command(card()));
      assertEquals(List.of(), answers);
      press(card(), KeyEvent.VK_ENTER);
    });
    assertEquals(List.of("start"), answers);
  }

  @Test
  void aSolveThatCannotStartSaysWhyAndEnterDoesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(SolveContent.outOfDate(language(), SHOWN, "The engine is not ready."));
      ask();
      var card = card();
      var reason = (JTextComponent) find(card, "solvePreviewReason");
      assertEquals("The engine is not ready.", reason.getText());
      assertTrue(reason.isVisible());
      press(card, KeyEvent.VK_ENTER);
      assertTrue(preview.waiting());
      ((JButton) find(card, "solvePreviewCancel")).doClick();
    });
    assertEquals(List.of("cancel"), answers);
  }

  // Plant: a disconnected engine read as one with nothing to solve, with Solve ready to press.
  @ParameterizedTest
  @EnumSource(
      value = LanguageServer.State.class,
      names = {"RELOADING", "STOPPED", "UNAVAILABLE"})
  void withoutAnEngineTheSolveOfEverythingOutOfDateSaysSoAndWaits(LanguageServer.State state)
      throws Exception {
    engine = state;
    findings.add(finding("trunk", "AE3005", "stale", "pending"));
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(
          () -> SolveContent.outOfDate(language(), SHOWN, null),
          () -> answers.add("start"),
          () -> answers.add("cancel"));
      var card = card();
      assertEquals(
          "The engine isn’t connected.",
          ((JTextComponent) find(card, "solvePreviewReason")).getText());
      assertEquals(List.of(), labels(card, "solvePreviewElement"));
      var listed = labels(find(card, "solvePreviewElements"), null);
      assertEquals(
          List.of("Studio can’t list the elements until the engine is connected."), listed);
      press(card, KeyEvent.VK_ENTER);
      assertTrue(preview.waiting(), "Solve is not available");

      engine = LanguageServer.State.PAUSED;
      preview.refresh();
      assertFalse(find(card, "solvePreviewReason").isVisible());
      assertEquals(List.of("trunk"), labels(card, "solvePreviewElement"));
    });
    assertEquals(List.of(), answers);
  }

  // Plants: a card that opens folded once one was folded; a fold that changes what every other
  // command block in Studio does.
  @Test
  void theCommandOpensForEachSolveAndHidingItChangesNoSetting() throws Exception {
    var written = new ArrayList<Boolean>();
    CommandBlock.remember(() -> false, written::add);
    try {
      SwingUtilities.invokeAndWait(() -> {
        content.set(SolveContent.outOfDate(language(), SHOWN, null));
        ask();
        var area = find(card(), "solveCommandPreview").getParent().getParent();
        assertTrue(area.isVisible());
        preview.doLayout();
        int open = card().getPreferredSize().height;
        ((JToggleButton) find(card(), "solveCommandToggle")).doClick(0);
        assertFalse(area.isVisible());
        preview.doLayout();
        assertTrue(card().getHeight() < open, card().getHeight() + " of " + open);
        press(card(), KeyEvent.VK_ENTER);
        ask();
        assertTrue(area.isVisible(), "the next solve shows its command");
      });
    } finally {
      CommandBlock.remember(() -> false, open -> {});
    }
    assertEquals(List.of(), written);
  }

  @Test
  void theSettingLeavesTheCallerToStartAtOnce() throws Exception {
    skipped = true;
    SwingUtilities.invokeAndWait(() -> {
      content.set(SolveContent.outOfDate(language(), SHOWN, null));
      assertNull(ask());
      assertFalse(preview.waiting());
      assertTrue(SolvePreviewSteps.showing(preview).isEmpty());
    });
    assertEquals(List.of(), answers);
  }

  private Runnable ask() {
    return preview.ask(content::get, () -> answers.add("start"), () -> answers.add("cancel"));
  }

  private JComponent card() {
    return SolvePreviewSteps.showing(preview).orElseThrow();
  }

  private static LanguageServer.Diagnostic finding(
      String element, String code, String cause, String standing) {
    return new LanguageServer.Diagnostic(
        "design.ae",
        0,
        0,
        1,
        standing.equals("pending") ? 3 : 1,
        code,
        "",
        cause,
        "The solved data for " + element + " is out of date.",
        null,
        "",
        "",
        element,
        true,
        standing);
  }

  private LanguageServer language() {
    InvocationHandler answer =
        (proxy, method, args) -> {
          if (method.getName().equals("diagnostics")) return List.copyOf(findings);
          if (method.getName().equals("state")) return engine;
          throw new UnsupportedOperationException(method.getName());
        };
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(), new Class<?>[] {LanguageServer.class}, answer);
  }
}
