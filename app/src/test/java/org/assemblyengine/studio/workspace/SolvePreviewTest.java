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

import java.awt.Container;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.JobClient.Pending;
import org.assemblyengine.studio.serve.JobClient.PendingSolve;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// What the solve preview lists and shows, what its keys do, and when it starts nothing.
class SolvePreviewTest {
  private static final String SHOWN = "ae --json solve --stale --snapshot 6eb8a0c9f7f4";

  private final List<LanguageServer.Diagnostic> findings = new ArrayList<>();
  private final AtomicReference<SolveContent> content = new AtomicReference<>();
  private final List<String> answers = new ArrayList<>();
  private boolean skipped;
  private SolveOrder.Answer answer;
  private LanguageServer.State engine = LanguageServer.State.READY;
  private Runnable engineChanged;
  private Throwable rejected;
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
        content.set(fromFindings(SHOWN, null));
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

  // The list for an engine that cannot say what a run would solve.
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
      content.set(fromFindings(SHOWN, null));
      var dismiss = ask();
      assertNotNull(dismiss);
      preview.doLayout();
      var card = card();
      assertEquals(List.of("bridge", "trunk", "cut"), labels(card, "solvePreviewElement"));
      assertEquals(
          List.of(
              "Waiting for another solve",
              "The design or the ground changed since the last solve",
              "Needs solve"),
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

  // Plants: the findings' order stands in for the engine's; an element the run leaves out is shown;
  // the note still says the order is unknown.
  @Test
  void listsTheElementsInTheEnginesOrder() throws Exception {
    findings.add(finding("surveyed", "AE3005", "stale", "pending"));
    answer =
        listed(
            List.of(
                solve("trunk", "road", "lay", "AE3005", "stale"),
                solve("bridge", "carried", "lay", "AE3003", "dependency"),
                solve("cut", "earthwork", "lay", "AE3005", "absent")),
            List.of());
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      assertEquals(List.of("trunk", "bridge", "cut"), labels(card, "solvePreviewElement"));
      assertEquals(
          List.of(
              "The design or the ground changed since the last solve",
              "Waiting for another solve",
              "Needs solve"),
          labels(card, "solvePreviewElementReason"));
      assertEquals(List.of(), labels(card, "solvePreviewElementProblem"));
      assertEquals(
          "Nothing in the site changes until you accept the results in Review.",
          text(card, "solvePreviewNote"));
      assertFalse(find(card, "solvePreviewReason").isVisible());
      press(card, KeyEvent.VK_ENTER);
    });
    assertEquals(List.of("start"), answers);
  }

  // Plants: the list goes with the refusal, so nobody sees which element stops the run; an element
  // of another kind is said to have no solver when it may have several.
  @Test
  void anElementWithoutASolverIsMarkedInTheListAndBlocksSolve() throws Exception {
    answer =
        listed(
            List.of(
                solve("trunk", "road", "lay", "AE3005", "stale"),
                solve("bridge", "carried", null, "AE3003", "dependency"),
                solve("span", "carried", null, "AE3005", "stale"),
                solve("cut", "earthwork", null, "AE3005", "stale")),
            List.of(refusal("no_solver", "bridge")));
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      assertEquals(List.of("trunk", "bridge", "span", "cut"), labels(card, "solvePreviewElement"));
      assertEquals(
          List.of(
              "No solver for this kind",
              "No solver for this kind",
              "No single solver for this kind"),
          labels(card, "solvePreviewElementProblem"));
      assertEquals(
          "The pending solves cannot run: no_solver for bridge.",
          text(card, "solvePreviewFinding"));
      assertEquals(List.of("AE8029"), labels(card, "solvePreviewFindingCode"));
      assertEquals("The engine would refuse this solve.", text(card, "solvePreviewReason"));
      press(card, KeyEvent.VK_ENTER);
      assertTrue(preview.waiting(), "Solve is blocked");
    });
    assertEquals(List.of(), answers);
  }

  // Plant: a run that would refuse to start is listed as one that will run.
  @ParameterizedTest
  @ValueSource(strings = {"cycle", "ambiguous_solver", "locked_library"})
  void anyOtherRefusalStandsWhereTheListWouldAndBlocksSolve(String cause) throws Exception {
    var solves =
        cause.equals("cycle")
            ? List.<PendingSolve>of()
            : List.of(solve("trunk", "road", null, "AE3005", "stale"));
    answer = listed(solves, List.of(refusal(cause, "trunk")));
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      assertEquals(List.of(), labels(card, "solvePreviewElement"));
      assertNull(find(card, "solvePreviewEmpty"), "nothing claims that no element is pending");
      assertEquals(
          "The pending solves cannot run: " + cause + " for trunk.",
          text(card, "solvePreviewFinding"));
      assertEquals("The engine would refuse this solve.", text(card, "solvePreviewReason"));
      press(card, KeyEvent.VK_ENTER);
      assertTrue(preview.waiting(), "Solve is blocked");
    });
    assertEquals(List.of(), answers);
  }

  // Plant: a design error stops the run and the preview does not say where it is.
  @Test
  void aFindingWithAPlaceNamesTheFileAndLine() throws Exception {
    answer =
        listed(
            List.of(),
            List.of(
                new EngineFinding("AE2001", "unknown_name", "Unknown.", "links.ae", 3L, 5L, null)));
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> {}, () -> {});
      assertEquals(List.of("AE2001 · links.ae:3"), labels(card(), "solvePreviewFindingCode"));
    });
  }

  // Plant: a place is cut from its end, which loses the line the builder goes to.
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "districts/north/walls/wall.ae:12 | 60 | AE3003 · districts/north/walls/wall.ae:12",
        "districts/north/walls/wall.ae:12 | 30 | AE3003 · districts…/wall.ae:12",
        "districts/north/walls/wall.ae:12 | 12 | …/wall.ae:12",
        "districts/north/walls/wall.ae:12 | 9  | …ll.ae:12",
        "a_long_file_name_of_a_wall.ae:12 | 16 | …of_a_wall.ae:12"
      })
  void aPlaceIsCutBeforeItsFileAndItsLineStays(String place, int width, String shown) {
    assertEquals(shown, SolvePreviewCard.fit("AE3003", place, String::length, width));
  }

  @Test
  void anOrderTheEngineDoesNotKnowReadsApartFromNothingPending() {
    var unknown = new SolveOrder.Answer.Listed(new Pending("", Optional.empty(), List.of()));
    var none = listed(List.of(), List.of());
    assertEquals(
        "The engine can’t list the elements for this design.", content(unknown, null).empty());
    assertNull(content(unknown, null).unavailable());
    assertEquals("The engine names no element that needs a solve.", content(none, null).empty());
  }

  // Plant: an engine that cannot list the order says nothing of the refusal it does give.
  @Test
  void aRefusalIsShownThoughTheEngineDoesNotKnowTheOrder() throws Exception {
    answer =
        new SolveOrder.Answer.Listed(
            new Pending("", Optional.empty(), List.of(refusal("cycle", "a, b"))));
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> {}, () -> {});
      assertEquals(
          "The pending solves cannot run: cycle for a, b.", text(card(), "solvePreviewFinding"));
      assertEquals("The engine would refuse this solve.", text(card(), "solvePreviewReason"));
    });
  }

  // Plants: a run that cannot load the chosen snapshot or block list is offered; the card says why
  // twice, or says nothing of it while Studio has its own reason.
  @ParameterizedTest
  @CsvSource({"snapshot, world snapshot", "registry, block list"})
  void anInputTheEngineNamedAsUnusableBlocksSolve(String input, String name) throws Exception {
    rejected = rejection(input);
    var why = "The engine couldn’t use the selected " + name + ".";
    var unknown = new SolveOrder.Answer.Listed(new Pending("", Optional.empty(), List.of()));
    for (var given :
        List.of(
            unknown,
            listed(List.of(), List.of()),
            listed(List.of(solve("trunk", "road", "lay", "AE3005", "stale")), List.of()),
            listed(List.of(), List.of(refusal("cycle", "a, b"))),
            new SolveOrder.Answer.NotCurrent(),
            new SolveOrder.Answer.Unsupported(),
            new SolveOrder.Answer.Stopped("Design checks stopped."),
            new SolveOrder.Answer.Failed("Studio couldn’t list the elements.")))
      assertEquals(why, content(given, null).unavailable(), given.toString());
    assertEquals(
        "The engine can’t list the elements for this design.", content(unknown, null).empty());
    assertEquals("Save first.", content(unknown, "Save first.").unavailable());
    assertEquals(why, content(unknown, "Save first.").empty());
    SwingUtilities.invokeAndWait(() -> {
      answer = unknown;
      preview.ask(this::current, () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      assertEquals(why, text(card, "solvePreviewReason"));
      press(card, KeyEvent.VK_ENTER);
      assertTrue(preview.waiting(), "Solve is blocked");

      rejected = null;
      preview.refresh();
      assertFalse(find(card, "solvePreviewReason").isVisible());
    });
    assertEquals(List.of(), answers);
  }

  // Plant: a timeout while choosing the files again blocks a solve that may well run.
  @Test
  void aFailureThatNamesNoInputLeavesSolveOn() {
    var unknown = new SolveOrder.Answer.Listed(new Pending("", Optional.empty(), List.of()));
    for (var failure : List.of(new TimeoutException(), rejection("something_else"))) {
      rejected = failure;
      assertEquals(
          "Studio couldn’t select the previous world snapshot or block list.",
          content(unknown, null).empty());
      assertNull(content(unknown, null).unavailable());
    }
  }

  // Plant: a stopped check shows the errors of the check before it, or blocks Solve.
  @Test
  void aStoppedCheckIsSaidInPlaceOfTheElementsAndTheSolveCanStart() throws Exception {
    findings.add(error("links.ae", 2, "AE2005", "Another block is also named b."));
    answer = new SolveOrder.Answer.Stopped("Design checks stopped because they took too long.");
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      assertEquals(List.of(), labels(card, "solvePreviewElement"));
      assertNull(find(card, "solvePreviewFinding"));
      assertEquals(
          "Design checks stopped because they took too long. Studio can’t list the elements until"
              + " then.",
          text(card, "solvePreviewEmpty"));
      assertFalse(find(card, "solvePreviewReason").isVisible());
      press(card, KeyEvent.VK_ENTER);
    });
    assertEquals(List.of("start"), answers);
  }

  // Plant: an error that has no place is given a line.
  @Test
  void anErrorWithoutAPlaceShowsNoLineNumber() throws Exception {
    findings.add(
        new LanguageServer.Diagnostic(
            "links.ae",
            0,
            0,
            0,
            1,
            "AE2002",
            "",
            "cause",
            "Somewhere.",
            null,
            "",
            "",
            null,
            false,
            null));
    answer = new SolveOrder.Answer.NotCurrent();
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> {}, () -> {});
      assertEquals(List.of("AE2002 · links.ae"), labels(card(), "solvePreviewFindingCode"));
    });
  }

  // Plants: a design that did not bind lists the elements of the one before; an error of a kit that
  // no member names, or an element waiting for a solve, is listed as an error to fix.
  @Test
  void aDesignThatDidNotBindShowsItsErrorsInPlaceOfTheElements() throws Exception {
    findings.add(finding("trunk", "AE3005", "stale", "pending"));
    findings.add(error("kits/spare.aekit", 0, "AE2002", "A kit nobody names."));
    findings.add(error("links.ae", 2, "AE2005", "Another block is also named b."));
    answer = new SolveOrder.Answer.NotCurrent();
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      assertEquals(List.of(), labels(card, "solvePreviewElement"));
      assertEquals("Another block is also named b.", text(card, "solvePreviewFinding"));
      assertEquals(List.of("AE2005 · links.ae:3"), labels(card, "solvePreviewFindingCode"));
      assertEquals("The design has errors to fix.", text(card, "solvePreviewReason"));
      press(card, KeyEvent.VK_ENTER);
      assertTrue(preview.waiting(), "Solve is blocked");
    });
    assertEquals(List.of(), answers);
  }

  // Plant: a finding about the finished plan is listed as keeping the design from being checked.
  @Test
  void aDesignThatDidNotBindDoesNotListWhatStopsOnlyThePlan() throws Exception {
    findings.add(error("links.ae", 4, "AE5004", "Snow would lose what holds it."));
    answer = new SolveOrder.Answer.NotCurrent();
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> {}, () -> {});
      var card = card();
      assertNull(find(card, "solvePreviewFinding"));
      assertEquals("The design could not be checked.", text(card, "solvePreviewReason"));

      preview.cancel();
      findings.add(error("links.ae", 2, "AE2005", "Another block is also named b."));
      preview.ask(this::current, () -> {}, () -> {});
      assertEquals(List.of("AE2005 · links.ae:3"), labels(card(), "solvePreviewFindingCode"));
    });
  }

  @Test
  void aDesignThatDidNotBindWithNoKnownErrorSaysItCouldNotBeChecked() throws Exception {
    findings.add(error("kits/spare.aekit", 0, "AE2002", "A kit nobody names."));
    answer = new SolveOrder.Answer.NotCurrent();
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      assertNull(find(card, "solvePreviewFinding"));
      assertEquals(
          "Studio can’t list the elements until the design is checked.",
          text(card, "solvePreviewEmpty"));
      assertEquals("The design could not be checked.", text(card, "solvePreviewReason"));
      press(card, KeyEvent.VK_ENTER);
      assertTrue(preview.waiting(), "Solve is blocked");
    });
    assertEquals(List.of(), answers);
  }

  // Plant: a finding is measured unwrapped, so the card is too short for what it shows.
  @Test
  void theCardIsAsTallAsItsFindingsAreAtItsWidth() throws Exception {
    var shortOne = List.of(refusal("cycle", "a, b"));
    var longOne =
        List.of(
            new EngineFinding(
                "AE3003",
                "refused",
                "The wall crosses the basin and has no footing there. ".repeat(12),
                null,
                null,
                null,
                null));
    SwingUtilities.invokeAndWait(() -> {
      answer = listed(List.of(), shortOne);
      preview.ask(this::current, () -> {}, () -> {});
      var card = (SolvePreviewCard) card();
      int one = card.heightAt(600);
      answer = listed(List.of(), longOne);
      preview.refresh();
      int wrapped = card.heightAt(600);
      assertTrue(wrapped > one + 60, one + " then " + wrapped);
      assertTrue(card.heightAt(360) > wrapped, "a narrower card is taller");
    });
  }

  // Plants: a survey's card with a solve's button or an empty command block, and a long value that
  // takes its label off the card or loses the name of its file.
  @Test
  void aSurveysCardKeepsItsLabelsAndTheFileNameOfALongPath() throws Exception {
    var path =
        "structures/north_shore/retaining_walls/generated_from_surveys/"
            + "copied_style_of_the_old_harbour_wall_north.ae";
    var box = new Jobs.Box(new Jobs.Cell(0, 0, 0), new Jobs.Cell(1, 1, 1));
    var survey = new ExtensionJobs.Survey("Copy Style", box, Map.of(), path, null);
    SwingUtilities.invokeAndWait(() -> {
      var card = new SolvePreviewCard(() -> {}, () -> {});
      card.ask(SolveContent.survey(survey));
      card.setSize(640, card.heightAt(640));
      layOut(card);

      assertEquals("Run survey", ((JButton) find(card, "solvePreviewStart")).getText());
      var command =
          SwingUtilities.getAncestorOfClass(CommandBlock.class, find(card, "solveCommandPreview"));
      assertFalse(command.isVisible(), "a survey has no command to show");
      var listed = (JComponent) find(card, "solvePreviewElements");
      var lines = Stream.of(listed.getComponents()).filter(line -> line instanceof JPanel).toList();
      var last = (JPanel) lines.getLast();
      var label = (JLabel) find(last, "solvePreviewElement");
      var value = (JLabel) find(last, "solvePreviewElementReason");
      assertEquals("New elements", label.getText());
      assertTrue(label.getWidth() >= label.getPreferredSize().width, "the label is whole");
      assertTrue(value.getX() + value.getWidth() <= last.getWidth(), "the value is on the card");
      var shown = value.getText();
      assertTrue(shown.contains("…") && shown.length() < path.length(), shown);
      assertTrue(shown.endsWith("/copied_style_of_the_old_harbour_wall_north.ae"), shown);
      assertEquals(path, value.getToolTipText());
      assertEquals(path, value.getAccessibleContext().getAccessibleName());
    });
  }

  private static void layOut(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents())
      if (child instanceof Container container) layOut(container);
  }

  // Plant: a refusal of the run, or an error of the design, hides why Studio itself can't start it,
  // which comes first.
  @Test
  void studiosOwnReasonOutranksWhatTheEngineRefuses() {
    findings.add(error("links.ae", 2, "AE2005", "Another block is also named b."));
    var own = "Save the design files first.";
    var refused = listed(List.of(), List.of(refusal("cycle", "a, b")));
    assertEquals(own, content(refused, own).unavailable());
    var unbound = content(new SolveOrder.Answer.NotCurrent(), own);
    assertEquals(own, unbound.unavailable());
    assertEquals(1, unbound.findings().size(), "the errors stay listed");
  }

  // Plant: a slow or failed answer holds the preview back, blocks Solve or keeps an old list.
  @Test
  void anAnswerStillToComeOrFailedIsSaidInPlaceOfTheListAndBlocksNothing() throws Exception {
    answer = listed(List.of(solve("trunk", "road", "lay", "AE3005", "stale")), List.of());
    var said =
        Map.<SolveOrder.Answer, String>of(
            new SolveOrder.Answer.Checking(),
            "Waiting for the engine to check the design…",
            new SolveOrder.Answer.Asking(),
            "Asking the engine for the solve order…",
            new SolveOrder.Answer.Failed("Studio couldn’t list the elements."),
            "Studio couldn’t list the elements.");
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(this::current, () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      said.forEach((next, words) -> {
        answer = next;
        preview.refresh();
        assertEquals(List.of(), labels(card, "solvePreviewElement"));
        assertEquals(words, text(card, "solvePreviewEmpty"));
        assertFalse(find(card, "solvePreviewReason").isVisible());
      });
      press(card, KeyEvent.VK_ENTER);
    });
    assertEquals(List.of("start"), answers);
  }

  @Test
  void enterStartsOnceAndEscClosesWithoutStarting() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(fromFindings(SHOWN, null));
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

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aLateExplanationLetsTheFirstPressStartTheSolve(boolean mouse) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(previewOf(new SolveContent.Row("trunk", null, null, false, null)));
      ask();
      content.set(previewOf(explained("trunk")));
      start(mouse);
      assertFalse(preview.waiting());
    });
    assertEquals(List.of("start"), answers);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aChangedElementNeedsConfirmationEvenWithTheSameCommand(boolean mouse) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(previewOf(explained("trunk")));
      ask();
      content.set(previewOf(new SolveContent.Row("branch", null, null, false, null)));
      start(mouse);
      assertEquals(List.of(), answers);
      assertEquals(List.of("branch"), labels(card(), "solvePreviewElement"));
      content.set(previewOf(explained("branch")));
      preview.refresh();
      assertEquals(
          List.of("The design or the ground changed since the last solve"),
          labels(card(), "solvePreviewElementReason"));
      assertConfirmation();
      start(mouse);
    });
    assertEquals(List.of("start"), answers);
  }

  @Test
  void aChangedSurveyInputNeedsConfirmation() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(previewOf(SolveContent.Row.field("From", "X 1, Y 2, Z 3")));
      ask();
      content.set(previewOf(SolveContent.Row.field("From", "X 4, Y 2, Z 3")));
      start(false);
      assertEquals(List.of(), answers);
      assertConfirmation();
    });
  }

  private static SolveContent.Row explained(String name) {
    return new SolveContent.Row(
        name,
        "The design or the ground changed since the last solve",
        "The solved data is stale.",
        false,
        null);
  }

  private static SolveContent previewOf(SolveContent.Row row) {
    return new SolveContent("Solve", "Note.", List.of(row), List.of(), "", SHOWN, null);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCommandChangeBetweenPressAndReleaseNeedsASeparatePress(boolean mouse) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(fromFindings(SHOWN, null));
      ask();
      pressAcrossRefresh(mouse, fromFindings(SHOWN + "a", null));
      assertEquals(List.of(), answers);
      assertEquals(SHOWN + "a", command(card()));
      assertConfirmation();
      var button = (JButton) find(card(), "solvePreviewStart");
      buttonInput(button, mouse, false);
      buttonInput(button, mouse, true);
    });
    assertEquals(List.of("start"), answers);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aLateExplanationBetweenPressAndReleaseLetsTheSolveStart(boolean mouse) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(previewOf(new SolveContent.Row("trunk", null, null, false, null)));
      ask();
      pressAcrossRefresh(mouse, previewOf(explained("trunk")));
    });
    assertEquals(List.of("start"), answers);
  }

  private void pressAcrossRefresh(boolean mouse, SolveContent next) {
    layOut(preview);
    var button = (JButton) find(card(), "solvePreviewStart");
    buttonInput(button, mouse, false);
    assertTrue(button.getModel().isPressed());
    content.set(next);
    preview.refresh();
    buttonInput(button, mouse, true);
  }

  @Test
  void holdingEnterCannotConfirmTheChangedCommand() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(fromFindings(SHOWN, null));
      ask();
      var field = find(card(), "solvePreviewNote");
      content.set(fromFindings(SHOWN + "a", null));
      // In a headless test the focus manager dispatches the key but has no focused window
      // to invoke the card's binding. Invoke it only for presses that got through.
      var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      KeyEventDispatcher binding =
          event -> {
            if (event.getID() == KeyEvent.KEY_PRESSED) press(card(), KeyEvent.VK_ENTER);
            return true;
          };
      keys.addKeyEventDispatcher(binding);
      try {
        send(field, KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER);
        assertConfirmation();
        send(field, KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER);
        assertEquals(List.of(), answers);
        send(field, KeyEvent.KEY_RELEASED, KeyEvent.VK_ENTER);
        send(field, KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER);
      } finally {
        keys.removeKeyEventDispatcher(binding);
      }
    });
    assertEquals(List.of("start"), answers);
  }

  private void start(boolean mouse) {
    if (!mouse) {
      press(card(), KeyEvent.VK_ENTER);
      return;
    }
    layOut(preview);
    var button = (JButton) find(card(), "solvePreviewStart");
    buttonInput(button, true, false);
    buttonInput(button, true, true);
  }

  private static void buttonInput(JButton button, boolean mouse, boolean release) {
    if (mouse) {
      int id = release ? MouseEvent.MOUSE_RELEASED : MouseEvent.MOUSE_PRESSED;
      button.dispatchEvent(new MouseEvent(button, id, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1));
    } else {
      var key = KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, release);
      var action = button.getInputMap().get(key);
      button.getActionMap().get(action).actionPerformed(new ActionEvent(button, 0, null));
    }
  }

  private void assertConfirmation() {
    assertTrue(find(card(), "solvePreviewReason").isVisible());
    assertEquals(
        "The preview changed. Check it and press Solve again to continue.",
        text(card(), "solvePreviewReason"));
  }

  // Plant: Enter runs a command the builder has not seen after the site changed under the preview.
  @Test
  void aChangeIsShownBeforeEnterRunsIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(fromFindings(SHOWN, null));
      ask();
      content.set(fromFindings(SHOWN + "a", null));
      press(card(), KeyEvent.VK_ENTER);
      assertEquals(SHOWN + "a", command(card()));
      assertEquals(List.of(), answers);
      assertConfirmation();
      press(card(), KeyEvent.VK_ENTER);
    });
    assertEquals(List.of("start"), answers);
  }

  @Test
  void aSolveThatCannotStartSaysWhyAndEnterDoesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      content.set(fromFindings(SHOWN, "The engine is not ready."));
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
          () -> fromFindings(SHOWN, null), () -> answers.add("start"), () -> answers.add("cancel"));
      var card = card();
      assertEquals(
          "The engine isn’t connected.",
          ((JTextComponent) find(card, "solvePreviewReason")).getText());
      assertEquals(List.of(), labels(card, "solvePreviewElement"));
      assertEquals(
          "Studio can’t list the elements until the engine is connected.",
          text(card, "solvePreviewEmpty"));
      var asked = new AtomicInteger();
      SolveContent.outOfDate(
          language(),
          () -> {
            asked.incrementAndGet();
            return new SolveOrder.Answer.Asking();
          },
          SHOWN,
          null);
      assertEquals(0, asked.get(), "nothing is asked of an engine that isn't connected");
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
        content.set(fromFindings(SHOWN, null));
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
      content.set(fromFindings(SHOWN, null));
      assertNull(ask());
      assertFalse(preview.waiting());
      assertTrue(SolvePreviewSteps.showing(preview).isEmpty());
    });
    assertEquals(List.of(), answers);
  }

  private SolveContent fromFindings(String command, String unavailable) {
    return SolveContent.outOfDate(
        language(), SolveOrder.Answer.Unsupported::new, command, unavailable);
  }

  private SolveContent current() {
    return content(answer, null);
  }

  private SolveContent content(SolveOrder.Answer given, String unavailable) {
    return SolveContent.outOfDate(language(), () -> given, SHOWN, unavailable);
  }

  private static SolveOrder.Answer listed(List<PendingSolve> solves, List<EngineFinding> refused) {
    return new SolveOrder.Answer.Listed(new Pending("", Optional.of(solves), refused));
  }

  private static PendingSolve solve(
      String element, String kind, String solver, String code, String cause) {
    return new PendingSolve(
        element,
        kind,
        Optional.ofNullable(solver).map(name -> "test.chain"),
        Optional.ofNullable(solver),
        new EngineFinding(code, cause, "Waits.", null, null, null, element));
  }

  private static ServeRefusal rejection(String input) {
    return new ServeRefusal(
        -32803, "Context rejected", Map.of("problems", List.of(Map.of("input", input))));
  }

  private static EngineFinding refusal(String cause, String name) {
    return new EngineFinding(
        "AE8029",
        cause,
        "The pending solves cannot run: " + cause + " for " + name + ".",
        null,
        null,
        null,
        name);
  }

  private static String text(JComponent card, String name) {
    return ((JTextComponent) find(card, name)).getText();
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

  private static LanguageServer.Diagnostic error(
      String file, int line, String code, String message) {
    return new LanguageServer.Diagnostic(
        file, line, 0, 1, 1, code, "", "cause", message, null, "", "", null, true, null);
  }

  private LanguageServer language() {
    InvocationHandler answer =
        (proxy, method, args) -> {
          if (method.getName().equals("diagnostics")) return List.copyOf(findings);
          if (method.getName().equals("state")) return engine;
          if (method.getName().equals("savedInputFailure")) return Optional.ofNullable(rejected);
          throw new UnsupportedOperationException(method.getName());
        };
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(), new Class<?>[] {LanguageServer.class}, answer);
  }
}
