package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Toolkit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionSession.Recovery;
import org.assemblyengine.studio.extensions.ExtensionSession.UnavailableExtension;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Several windows with the same question about an extension, and a question that waits in one
/// window. A question stays open the way a modal dialog does: a later one opens inside it, and the
/// earlier call cannot return before the later ones have closed. Its choice still counts when it is
/// made, so it does not wait for that.
///
/// A window that pins [#SAVED] after the extensions in question shows how far it has got: that one
/// needs no question and is looked up last, so once it has loaded the window has handed every
/// earlier question to its queue.
@Timeout(60)
class ExtensionSharedQuestionTest {
  // Component ids, in the order Studio loads them.
  private static final String ASH = "ash";
  private static final String BIRCH = "birch";
  private static final String YEW = "yew";
  private static final String YUCCA = "yucca";
  private static final String SAVED = "zinc";

  @TempDir Path temporary;
  private final List<Window> windows = new ArrayList<>();
  // Which window was asked about which extension, in order. Only the EDT touches it.
  private final List<String> asked = new ArrayList<>();
  private final Map<String, Question> questions = new ConcurrentHashMap<>();
  private final Map<String, String> digests = new LinkedHashMap<>();

  private enum Departure {
    CLOSE,
    LOCK_CHANGE
  }

  private enum Withdrawal {
    CLOSE,
    LOCK_CHANGE,
    FORGET
  }

  /// One question, under the title of the window and the name of the extension.
  private static final class Question {
    private final HeldQuestion held = new HeldQuestion();
    // Only the EDT touches the rest.
    private Consumer<LoadChoice> reply;
    private LoadChoice returns = LoadChoice.LOAD;
    private Runnable beforeReturn = () -> {};
    private boolean returned;
  }

  /// @param onStop runs as each module stops, on the EDT
  private record Window(
      Path site,
      ExtensionSession session,
      List<Notice> notices,
      List<Notice> invalidated,
      AtomicReference<Runnable> onStop) {}

  @BeforeEach
  void installTheme() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      return null;
    });
  }

  @AfterEach
  void closeWindowsAndTheirQuestions() throws Exception {
    edt(() -> {
      for (var window : windows) window.session().close();
      return null;
    });
    questions.values().forEach(question -> question.held.answer());
    edt(() -> null);
  }

  @Test
  void aSecondWindowAsksAtOnceAboutAQuestionThatWaitsInTheFirst() throws Exception {
    var one = open("one", ASH, YEW, SAVED);
    awaitAsked("one " + ASH);
    awaitLoaded(one, SAVED);
    var two = open("two", YEW);
    awaitAsked("two " + YEW);
    click("two " + YEW, true);
    finish(two);
    awaitLoaded(one, YEW);
    assertFalse(one.session().ready().isDone(), "the first question is still open");
    assertEquals(List.of(YEW), loaded(two));

    click("one " + ASH, true);
    finish(one);
    assertEquals(List.of(ASH, YEW, SAVED), loaded(one));
    assertEquals(List.of("one ash", "two yew"), asked());
    assertNoNotices(one, two);
  }

  @Test
  void ofTwoWindowsThatWaitBehindTheirOwnQuestionsTheFirstToReachItAsks() throws Exception {
    var one = open("one", ASH, YEW, SAVED);
    awaitAsked("one " + ASH);
    awaitLoaded(one, SAVED);
    var two = open("two", BIRCH, YEW, SAVED);
    awaitAsked("two " + BIRCH);
    awaitLoaded(two, SAVED);

    click("two " + BIRCH, true);
    awaitAsked("two " + YEW);
    click("two " + YEW, true);
    finish(two);
    click("one " + ASH, true);
    finish(one);

    assertEquals(List.of("one ash", "two birch", "two yew"), asked());
    assertEquals(List.of(ASH, YEW, SAVED), loaded(one));
    assertEquals(List.of(BIRCH, YEW, SAVED), loaded(two));
    assertNoNotices(one, two);
  }

  @ParameterizedTest
  @EnumSource(Departure.class)
  void aSecondWindowAsksWhenTheFirstGoesWhileTheQuestionWaitsThere(Departure departure)
      throws Exception {
    var one = open("one", ASH, YEW, SAVED);
    awaitAsked("one " + ASH);
    awaitLoaded(one, SAVED);
    var two = open("two", BIRCH, YEW, SAVED);
    awaitAsked("two " + BIRCH);
    awaitLoaded(two, SAVED);

    leave(one, departure);
    click("two " + BIRCH, true);
    awaitAsked("two " + YEW);
    click("two " + YEW, true);
    finish(two);
    click("one " + ASH, true);
    awaitReturned("one " + ASH);

    assertEquals(List.of("one ash", "two birch", "two yew"), asked());
    assertEquals(List.of(BIRCH, YEW, SAVED), loaded(two));
    assertEquals(Map.of(BIRCH, true, YEW, true, SAVED, true), saved());
    assertNoNotices(one, two);
  }

  @ParameterizedTest
  @EnumSource(Departure.class)
  void aSecondWindowAsksWhenTheFirstGoesWhileItsQuestionIsOpen(Departure departure)
      throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);
    assertEquals(List.of("one yew"), asked());

    leave(one, departure);
    awaitAsked("two " + YEW);
    click("two " + YEW, false);
    finish(two);
    // The window that left allows it afterwards, which must not count.
    click("one " + YEW, true);
    awaitReturned("one " + YEW);

    assertEquals(List.of("one yew", "two yew"), asked());
    assertEquals(List.of(SAVED), loaded(two));
    assertEquals(Map.of(YEW, false, SAVED, true), saved());
    assertEquals(unavailable(YEW, Recovery.FORGET_DECISION), unavailable(two));
    assertNoNotices(one, two);
  }

  @Test
  void aWindowStandsByForAQuestionOpenElsewhereAndGoesOnToItsNextOne() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", ASH, YEW, YUCCA, SAVED);
    awaitAsked("two " + ASH);
    awaitLoaded(two, SAVED);

    click("two " + ASH, true);
    awaitAsked("two " + YUCCA);
    assertEquals(List.of("one yew", "two ash", "two yucca"), asked());

    leave(one, Departure.CLOSE);
    assertEquals(
        List.of("one yew", "two ash", "two yucca"), asked(), "a window asks one at a time");
    click("two " + YUCCA, true);
    awaitAsked("two " + YEW);
    click("two " + YEW, true);
    finish(two);

    assertEquals(List.of("one yew", "two ash", "two yucca", "two yew"), asked());
    assertEquals(List.of(ASH, YEW, YUCCA, SAVED), loaded(two));
    assertNoNotices(one, two);
  }

  @Test
  void whenTheAskingWindowClosesExactlyOneOfTheOthersAsks() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);
    var three = open("three", YEW, SAVED);
    awaitLoaded(three, SAVED);

    leave(one, Departure.CLOSE);
    awaitAsked("two " + YEW);
    assertEquals(List.of("one yew", "two yew"), asked());
    click("two " + YEW, true);
    finish(two);
    finish(three);

    assertEquals(List.of("one yew", "two yew"), asked());
    assertEquals(List.of(YEW, SAVED), loaded(two));
    assertEquals(List.of(YEW, SAVED), loaded(three));
    assertNoNotices(one, two, three);
  }

  @Test
  void aWindowThatClosedWhileItStoodByIsNotAsked() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);
    var three = open("three", YEW, SAVED);
    awaitLoaded(three, SAVED);

    leave(two, Departure.CLOSE);
    leave(one, Departure.CLOSE);
    awaitAsked("three " + YEW);
    click("three " + YEW, true);
    finish(three);

    assertEquals(List.of("one yew", "three yew"), asked());
    assertEquals(List.of(YEW, SAVED), loaded(three));
  }

  @Test
  void onceEveryWindowThatOfferedHasGoneALaterOpenAsksAgain() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);
    leave(one, Departure.CLOSE);
    awaitAsked("two " + YEW);
    leave(two, Departure.CLOSE);

    var three = open("three", YEW);
    awaitAsked("three " + YEW);
    click("three " + YEW, true);
    finish(three);
    click("two " + YEW, false);
    click("one " + YEW, false);
    awaitReturned("one " + YEW);

    assertEquals(List.of("one yew", "two yew", "three yew"), asked());
    assertEquals(List.of(YEW), loaded(three));
    assertEquals(true, saved().get(YEW));
    assertNoNotices(one, two, three);
  }

  @Test
  void anAnswerThatArrivesAsItsWindowClosesIsNotUsed() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);

    edt(() -> {
      one.session().close();
      return null;
    });
    click("one " + YEW, false);
    awaitAsked("two " + YEW);
    assertEquals(Map.of(SAVED, true), saved());
    click("two " + YEW, true);
    finish(two);

    assertEquals(List.of("one yew", "two yew"), asked());
    assertEquals(List.of(YEW, SAVED), loaded(two));
    assertEquals(Map.of(YEW, true, SAVED, true), saved());
    assertNoNotices(one, two);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anAnswerGivenBeforeItsWindowClosesIsFinalForAll(boolean allowed) throws Exception {
    var tasks = new LinkedBlockingQueue<Runnable>();
    var gated = gated(tasks);
    var one = open("one", gated, YEW);
    next(tasks).run();
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);

    click("one " + YEW, allowed);
    awaitReturned("one " + YEW);
    var save = next(tasks);
    leave(one, Departure.CLOSE);
    save.run();
    finish(two);

    assertEquals(List.of("one yew"), asked());
    assertEquals(allowed ? List.of(YEW, SAVED) : List.of(SAVED), loaded(two));
    assertEquals(Map.of(YEW, allowed, SAVED, true), saved());
    assertNoNotices(one, two);
  }

  @Test
  void aWindowThatJoinsAfterTheAnswerAndClosesDoesNotCancelIt() throws Exception {
    var tasks = new LinkedBlockingQueue<Runnable>();
    var gated = gated(tasks);
    var one = open("one", gated, YEW);
    next(tasks).run();
    awaitAsked("one " + YEW);
    click("one " + YEW, true);
    awaitReturned("one " + YEW);
    var save = next(tasks);

    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);
    leave(two, Departure.CLOSE);
    save.run();
    finish(one);

    assertEquals(List.of("one yew"), asked());
    assertEquals(List.of(YEW), loaded(one));
    assertNoNotices(one, two);
  }

  @Test
  void aQuestionThatCannotBeShownFailsForEveryWindowThatJoined() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);
    edt(() -> {
      question("one " + YEW).beforeReturn =
          () -> {
            throw new IllegalStateException("Could not show the question");
          };
      return null;
    });

    closeWithoutReply("one " + YEW, true);
    finish(one);
    finish(two);

    assertEquals(List.of("one yew"), asked());
    for (var window : List.of(one, two))
      assertEquals(
          List.of("Studio couldn’t read or save your choice, so it didn’t load yew."),
          edt(() -> window.notices().stream().map(Notice::message).toList()));
    assertEquals(Map.of(SAVED, true), saved());
    var three = open("three", YEW);
    awaitAsked("three " + YEW);
    click("three " + YEW, true);
    finish(three);
    assertEquals(List.of(YEW), loaded(three));
  }

  @Test
  void aForgottenQuestionIsNotAskedByAWindowThatStoodBy() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);

    forget(two, YEW);
    finish(two);
    leave(one, Departure.CLOSE);

    assertEquals(List.of("one yew"), asked());
    assertEquals(List.of(SAVED), loaded(two));
    assertEquals(unavailable(YEW, Recovery.REOPEN_SITE), unavailable(two));
    assertNoNotices(one, two);
  }

  @ParameterizedTest
  @EnumSource(Withdrawal.class)
  void aWaitingQuestionThatIsNoLongerWantedIsNeverAsked(Withdrawal withdrawal) throws Exception {
    var one = open("one", ASH, YEW, SAVED);
    awaitAsked("one " + ASH);
    awaitLoaded(one, SAVED);

    switch (withdrawal) {
      case CLOSE -> leave(one, Departure.CLOSE);
      case LOCK_CHANGE -> leave(one, Departure.LOCK_CHANGE);
      case FORGET -> forget(one, YEW);
    }
    // A window that goes has finished already. Forget leaves the first question to be answered.
    assertEquals(withdrawal != Withdrawal.FORGET, one.session().ready().isDone());
    click("one " + ASH, true);
    awaitReturned("one " + ASH);
    finish(one);

    assertEquals(List.of("one ash"), asked());
    if (withdrawal == Withdrawal.FORGET) {
      assertEquals(List.of(ASH, SAVED), loaded(one));
      assertEquals(Map.of(ASH, true, SAVED, true), saved());
      assertEquals(unavailable(YEW, Recovery.REOPEN_SITE), unavailable(one));
    } else {
      assertEquals(List.of(), loaded(one));
      assertEquals(Map.of(SAVED, true), saved());
    }
    assertNoNotices(one);
  }

  @Test
  void aChoiceCountsAtOnceUnderAQuestionThatAnotherWindowOpenedLater() throws Exception {
    var one = open("one", ASH, YEW, SAVED);
    awaitAsked("one " + ASH);
    awaitLoaded(one, SAVED);
    var two = open("two", ASH, YEW, SAVED);
    awaitAsked("two " + YEW);

    click("one " + ASH, true);
    awaitLoaded(one, ASH);
    awaitLoaded(two, ASH);
    assertEquals(true, saved().get(ASH));
    assertFalse(returned("one " + ASH), "the later question still holds the call");

    click("two " + YEW, true);
    finish(one);
    finish(two);
    assertEquals(List.of("one ash", "two yew"), asked());
    assertEquals(List.of(ASH, YEW, SAVED), loaded(one));
    assertEquals(List.of(ASH, YEW, SAVED), loaded(two));
    assertNoNotices(one, two);
  }

  @Test
  void aRefusalUnderAnotherQuestionStandsAfterItsWindowCloses() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", ASH, YEW, SAVED);
    awaitAsked("two " + ASH);
    awaitLoaded(two, SAVED);

    click("one " + YEW, false);
    await("the refusal was not saved", () -> Boolean.FALSE.equals(saved().get(YEW)));
    leave(one, Departure.CLOSE);
    click("two " + ASH, true);
    finish(two);
    awaitReturned("one " + YEW);

    assertEquals(List.of("one yew", "two ash"), asked());
    assertEquals(Map.of(ASH, true, YEW, false, SAVED, true), saved());
    assertEquals(List.of(ASH, SAVED), loaded(two));
    assertEquals(unavailable(YEW, Recovery.FORGET_DECISION), unavailable(two));
    assertNoNotices(one, two);
  }

  @Test
  void aStaleQuestionOnScreenDoesNotHoldBackAChoiceMadeUnderIt() throws Exception {
    var one = open("one", ASH, YEW, SAVED);
    awaitAsked("one " + ASH);
    awaitLoaded(one, SAVED);
    var two = open("two", YEW);
    awaitAsked("two " + YEW);
    leave(two, Departure.LOCK_CHANGE);

    click("one " + ASH, true);
    awaitLoaded(one, ASH);
    assertEquals(true, saved().get(ASH));
    assertFalse(returned("two " + YEW), "the stale question is still on screen");

    // Its choice is not used. The window asks about yew once its own call has returned.
    click("two " + YEW, true);
    awaitAsked("one " + YEW);
    click("one " + YEW, false);
    finish(one);
    assertEquals(List.of("one ash", "two yew", "one yew"), asked());
    assertEquals(Map.of(ASH, true, YEW, false, SAVED, true), saved());
    assertNoNotices(one, two);
  }

  @Test
  void aPromptThatFailsAfterItsChoiceDoesNotUndoIt() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    edt(() -> {
      question("one " + YEW).beforeReturn =
          () -> {
            throw new IllegalStateException("Could not close the question");
          };
      return null;
    });

    click("one " + YEW, true);
    finish(one);
    assertEquals(List.of(YEW), loaded(one));
    assertEquals(Map.of(YEW, true), saved());
    assertNoNotices(one);
  }

  @Test
  void aFailureInAWindowThatHasGoneDoesNotFailTheOthers() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);
    edt(() -> {
      question("one " + YEW).beforeReturn =
          () -> {
            one.session().close();
            throw new IllegalStateException("The window went away");
          };
      return null;
    });

    closeWithoutReply("one " + YEW, true);
    awaitAsked("two " + YEW);
    click("two " + YEW, true);
    finish(two);
    assertEquals(List.of("one yew", "two yew"), asked());
    assertEquals(List.of(YEW, SAVED), loaded(two));
    assertNoNotices(one, two);
  }

  @Test
  void everyWindowLeftIsOfferedTheQuestionSoThatAFreeOneAsks() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", ASH, YEW, SAVED);
    awaitAsked("two " + ASH);
    awaitLoaded(two, SAVED);
    var three = open("three", YEW, SAVED);
    awaitLoaded(three, SAVED);

    leave(one, Departure.CLOSE);
    awaitAsked("three " + YEW);
    click("three " + YEW, true);
    finish(three);
    click("two " + ASH, true);
    finish(two);
    assertEquals(List.of("one yew", "two ash", "three yew"), asked());
    assertEquals(List.of(ASH, YEW, SAVED), loaded(two));
  }

  @Test
  void aWindowsWaitingQuestionsAreAskedInModuleOrder() throws Exception {
    var one = open("one", ASH, BIRCH, YEW, SAVED);
    awaitAsked("one " + ASH);
    awaitLoaded(one, SAVED);

    click("one " + ASH, true);
    await("no second question", () -> asked.size() == 2);
    assertEquals(List.of("one ash", "one birch"), asked());
    click("one " + BIRCH, true);
    awaitAsked("one " + YEW);
    click("one " + YEW, true);
    finish(one);
  }

  @Test
  void aWindowThatClosesDuringItsFirstLookupAsksNothing() throws Exception {
    var tasks = new LinkedBlockingQueue<Runnable>();
    var one = open("one", gated(tasks), ASH, YEW);
    var lookup = next(tasks);

    leave(one, Departure.CLOSE);
    lookup.run();
    drain(tasks);

    assertEquals(List.of(), asked());
    finish(one);
  }

  @Test
  void aLockChangeDuringTheFirstLookupFinishesTheSessionAtOnce() throws Exception {
    var tasks = new LinkedBlockingQueue<Runnable>();
    var one = open("one", gated(tasks), ASH);
    var lookup = next(tasks);
    var seen = new ArrayList<ExtensionSession.Availability>();
    edt(() -> {
      one.session().onAvailabilityChanged(() -> seen.add(one.session().availability()));
      return null;
    });

    leave(one, Departure.LOCK_CHANGE);

    assertTrue(one.session().ready().isDone(), "nothing else would finish it");
    var reopen = new UnavailableExtension(Optional.empty(), Recovery.REOPEN_SITE);
    assertEquals(
        List.of(new ExtensionSession.Availability(false, List.of(reopen))),
        edt(() -> List.copyOf(seen)));
    lookup.run();
    drain(tasks);
    assertEquals(List.of(), asked());
  }

  @ParameterizedTest
  @EnumSource(Departure.class)
  void aModuleThatPumpsEventsAsItStopsCannotOpenAQuestionInItsWindow(Departure departure)
      throws Exception {
    remember(ASH);
    var tasks = new LinkedBlockingQueue<Runnable>();
    var one = open("one", gated(tasks), ASH, YEW);
    next(tasks).run();
    awaitLoaded(one, ASH);
    var lookup = next(tasks);
    var stopped = new AtomicBoolean();
    // The second lookup ends while the first module shuts down.
    one.onStop()
        .set(() -> {
          lookup.run();
          pump();
          stopped.set(true);
        });

    switch (departure) {
      case CLOSE -> SwingUtilities.invokeLater(one.session()::close);
      case LOCK_CHANGE ->
          Files.writeString(one.site().resolve("ae.lock"), "\n", StandardOpenOption.APPEND);
    }
    await("the module did not stop", () -> stopped.get() || !asked.isEmpty());

    assertEquals(List.of(), asked());
  }

  @Test
  void leavingAForgottenQuestionKeepsTheNewOneShared() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    forget(one, YEW);
    var two = open("two", YEW);
    awaitAsked("two " + YEW);

    leave(one, Departure.CLOSE);
    var three = open("three", YEW, SAVED);
    awaitLoaded(three, SAVED);
    assertEquals(List.of("one yew", "two yew"), asked());

    click("two " + YEW, true);
    finish(two);
    finish(three);
    assertEquals(List.of(YEW), loaded(two));
    assertEquals(List.of(YEW, SAVED), loaded(three));
  }

  @Test
  void theLateReplyToAForgottenQuestionKeepsTheNewOneShared() throws Exception {
    var tasks = new LinkedBlockingQueue<Runnable>();
    var one = open("one", gated(tasks), YEW);
    next(tasks).run();
    awaitAsked("one " + YEW);
    // Forgotten from elsewhere, so that the write does not wait among the held tasks.
    new ExtensionConsent(state().resolve("extension-consent"))
        .forget("sha256:" + digests.get(YEW))
        .get(10, TimeUnit.SECONDS);
    var two = open("two", YEW);
    awaitAsked("two " + YEW);

    // The forgotten question ends only now, after the new one has started.
    click("one " + YEW, false);
    next(tasks).run();
    var three = open("three", YEW, SAVED);
    awaitLoaded(three, SAVED);
    assertEquals(List.of("one yew", "two yew"), asked());

    click("two " + YEW, true);
    finish(two);
    finish(three);
    assertEquals(List.of(YEW), loaded(two));
    assertEquals(List.of(YEW, SAVED), loaded(three));
    assertEquals(true, saved().get(YEW));
  }

  @Test
  void aQuestionClosedWithoutAChoiceIsNotRememberedAndTheNextOpenAsksAgain() throws Exception {
    var one = open("one", YEW);
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);
    dismiss("one " + YEW);
    finish(one);
    finish(two);
    assertEquals(List.of(), loaded(one));
    assertEquals(List.of(SAVED), loaded(two));
    assertFalse(saved().containsKey(YEW), "nothing was chosen");
    assertEquals(unavailable(YEW, Recovery.REOPEN_SITE), unavailable(one));
    assertEquals(unavailable(YEW, Recovery.REOPEN_SITE), unavailable(two));

    var three = open("three", YEW);
    awaitAsked("three " + YEW);
    click("three " + YEW, true);
    finish(three);
    assertEquals(List.of(YEW), loaded(three));
    assertEquals(true, saved().get(YEW));
  }

  private Window open(String title, String... extensions) throws Exception {
    return open(title, new ExtensionConsent(state().resolve("extension-consent")), extensions);
  }

  private Window open(String title, ExtensionConsent consent, String... extensions)
      throws Exception {
    Path site = site(title, extensions);
    List<Notice> notices = new ArrayList<>();
    List<Notice> invalidated = new ArrayList<>();
    var onStop = new AtomicReference<Runnable>(() -> {});
    var window =
        edt(() -> {
          var session =
              new ExtensionSession(
                  site,
                  state(),
                  host(site, notices::add, onStop),
                  prompt(title),
                  notices::add,
                  invalidated::add,
                  consent);
          session.start();
          return new Window(site, session, notices, invalidated, onStop);
        });
    windows.add(window);
    return window;
  }

  private Path state() {
    return temporary.resolve("state");
  }

  private LoadPrompt prompt(String title) {
    return (name, fingerprint, reply) -> {
      String key = title + " " + name;
      asked.add(key);
      var question = question(key);
      question.reply = reply;
      question.held.ask();
      question.beforeReturn.run();
      question.returned = true;
      return question.returns;
    };
  }

  private Question question(String key) {
    return questions.computeIfAbsent(key, unused -> new Question());
  }

  private void awaitAsked(String key) throws Exception {
    question(key).held.awaitOpen();
  }

  /// Chooses as the dialog's buttons do: the choice is replied, then the dialog closes. The call
  /// then returns the opposite, which shows wherever a late return still counts.
  private void click(String key, boolean allowed) throws Exception {
    edt(() -> {
      var question = question(key);
      question.returns = LoadChoice.of(!allowed);
      question.reply.accept(LoadChoice.of(allowed));
      return null;
    });
    question(key).held.answer();
  }

  /// Closes the question as Escape does, without either of its buttons.
  private void dismiss(String key) throws Exception {
    edt(() -> {
      var question = question(key);
      question.returns = LoadChoice.NONE;
      question.reply.accept(LoadChoice.NONE);
      return null;
    });
    question(key).held.answer();
  }

  /// Closes a dialog that replied nothing, so that `allowed` is what its call returns.
  private void closeWithoutReply(String key, boolean allowed) throws Exception {
    edt(() -> {
      question(key).returns = LoadChoice.of(allowed);
      return null;
    });
    question(key).held.answer();
  }

  // Whatever the window does with a return before it next asks has happened by the time this
  // returns.
  private void awaitReturned(String key) throws Exception {
    await(key + " did not return", () -> question(key).returned);
  }

  private boolean returned(String key) throws Exception {
    return edt(() -> question(key).returned);
  }

  private List<String> asked() throws Exception {
    return edt(() -> List.copyOf(asked));
  }

  private void leave(Window window, Departure departure) throws Exception {
    switch (departure) {
      case CLOSE ->
          edt(() -> {
            window.session().close();
            return null;
          });
      case LOCK_CHANGE -> {
        Files.writeString(window.site().resolve("ae.lock"), "\n", StandardOpenOption.APPEND);
        await("the lock change was not seen", () -> !window.invalidated().isEmpty());
      }
    }
    // Runs after the offers that leaving handed to other windows.
    edt(() -> null);
  }

  private void forget(Window window, String extension) throws Exception {
    String fingerprint = "sha256:" + digests.get(extension);
    edt(() -> window.session().forgetDecision(fingerprint)).get(10, TimeUnit.SECONDS);
  }

  private static void finish(Window window) throws Exception {
    window.session().ready().get(20, TimeUnit.SECONDS);
  }

  private static List<String> loaded(Window window) throws Exception {
    return edt(() ->
        window.session().loadedModules().stream()
            .map(ExtensionSession.LoadedModule::name)
            .toList());
  }

  private static void awaitLoaded(Window window, String name) throws Exception {
    await(
        name + " did not load",
        () ->
            window.session().loadedModules().stream()
                .anyMatch(module -> module.name().equals(name)));
  }

  private static List<UnavailableExtension> unavailable(String name, Recovery recovery) {
    return List.of(new UnavailableExtension(Optional.of(name), recovery));
  }

  private static List<UnavailableExtension> unavailable(Window window) throws Exception {
    return edt(() -> window.session().availability().unavailable());
  }

  private Map<String, Boolean> saved() {
    var saved = new LinkedHashMap<String, Boolean>();
    new ExtensionConsent(state().resolve("extension-consent"))
        .remembered()
        .forEach(decision -> saved.put(decision.name(), decision.allowed()));
    return saved;
  }

  private static void assertNoNotices(Window... windows) throws Exception {
    for (var window : windows)
      assertTrue(edt(() -> window.notices().isEmpty()), window.notices()::toString);
  }

  /// A site that pins these extensions. Packing a jar twice gives different bytes, so each
  /// extension is packed once and every site gets a copy of it.
  private Path site(String folder, String... extensions) throws Exception {
    Path site = Files.createDirectories(temporary.resolve(folder).resolve(".ae/components"));
    var components = new LinkedHashMap<String, Object>();
    for (String extension : extensions) {
      String digest = pack(extension);
      Files.copy(
          temporary.resolve("library/.ae/components/" + digest + ".jar"),
          site.resolve(digest + ".jar"));
      components.put(extension, "sha256:" + digest);
    }
    site = temporary.resolve(folder);
    Files.writeString(
        site.resolve("ae.lock"),
        Json.encode(Map.of("components", components, "libraries", Map.of())));
    return site;
  }

  private String pack(String extension) throws Exception {
    String packed = digests.get(extension);
    if (packed != null) return packed;
    Path library = Files.createDirectories(temporary.resolve("library"));
    Files.writeString(library.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}");
    String digest = StandInComponent.pin(library, extension, List.of());
    digests.put(extension, digest);
    if (extension.equals(SAVED)) remember(extension);
    return digest;
  }

  /// Saves an earlier choice to load this extension.
  private void remember(String extension) throws Exception {
    var decisions = Files.createDirectories(state().resolve("extension-consent"));
    Files.writeString(decisions.resolve(pack(extension) + ".decision"), "allowed\n");
  }

  private static ExtensionSession.Host host(
      Path site, Consumer<Notice> notices, AtomicReference<Runnable> onStop) {
    Workspace.Selection selection =
        new Workspace.Selection() {
          public Workspace.Selected current() {
            return new Workspace.Selected(List.of());
          }

          public Registration listen(Consumer<Workspace.Selected> listener) {
            return () -> {};
          }
        };
    Workspace.Camera camera =
        new Workspace.Camera() {
          public Workspace.CameraPlace current() {
            return fail("Unexpected camera read");
          }

          public Registration listen(Consumer<Workspace.CameraPlace> listener) {
            return fail("Unexpected camera listener");
          }

          public void requestMove(Workspace.CameraPlace place) {
            fail("Unexpected camera move");
          }
        };
    return new ExtensionSession.Host() {
      public ModuleContext createContext(String componentId) {
        return new ModuleContext(
            site, selection, camera, new TestModuleServices().bindings(), notices);
      }

      public void started(ExtensionSession.LoadedModule module) {}

      public void stopped(ExtensionSession.LoadedModule module) {
        onStop.get().run();
      }

      public void loadNotices(List<Notice> messages) {
        messages.forEach(notices);
      }
    };
  }

  private ExtensionConsent gated(LinkedBlockingQueue<Runnable> tasks) {
    return new ExtensionConsent(state().resolve("extension-consent"), tasks::add);
  }

  /// Runs held consent work, and what it posts, until there is no more of it.
  private static void drain(LinkedBlockingQueue<Runnable> tasks) throws Exception {
    edt(() -> null);
    for (var task = tasks.poll(); task != null; task = tasks.poll()) {
      task.run();
      edt(() -> null);
    }
  }

  // Runs what is already queued on the EDT, as a module's shutdown can.
  private static void pump() {
    var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    SwingUtilities.invokeLater(() -> SwingUtilities.invokeLater(loop::exit));
    loop.enter();
  }

  private static Runnable next(LinkedBlockingQueue<Runnable> tasks) throws Exception {
    Runnable task = tasks.poll(10, TimeUnit.SECONDS);
    assertNotNull(task, "Expected background consent work");
    return task;
  }

  private static void await(String failure, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (!edt(condition)) {
      assertTrue(System.nanoTime() < deadline, failure);
      Thread.sleep(5);
    }
  }

  private static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
