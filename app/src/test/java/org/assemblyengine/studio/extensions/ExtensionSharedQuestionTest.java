package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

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
import java.util.function.BiPredicate;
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
/// window. A question stays open the way a modal dialog does, so a later one opens inside it, and
/// an earlier one cannot return before the later ones have.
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
    private boolean reply = true;
    private Runnable beforeReply = () -> {};
    private boolean returned;
  }

  private record Window(
      Path site, ExtensionSession session, List<Notice> notices, List<Notice> invalidated) {}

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
    answer("two " + YEW, true);
    finish(two);
    awaitLoaded(one, YEW);
    assertFalse(one.session().ready().isDone(), "the first question is still open");
    assertEquals(List.of(YEW), loaded(two));

    answer("one " + ASH, true);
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

    answer("two " + BIRCH, true);
    awaitAsked("two " + YEW);
    answer("two " + YEW, true);
    finish(two);
    answer("one " + ASH, true);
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
    answer("two " + BIRCH, true);
    awaitAsked("two " + YEW);
    answer("two " + YEW, true);
    finish(two);
    answer("one " + ASH, true);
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
    answer("two " + YEW, false);
    finish(two);
    // The window that left allows it afterwards, which must not count.
    answer("one " + YEW, true);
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

    answer("two " + ASH, true);
    awaitAsked("two " + YUCCA);
    assertEquals(List.of("one yew", "two ash", "two yucca"), asked());

    leave(one, Departure.CLOSE);
    assertEquals(
        List.of("one yew", "two ash", "two yucca"), asked(), "a window asks one at a time");
    answer("two " + YUCCA, true);
    awaitAsked("two " + YEW);
    answer("two " + YEW, true);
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
    answer("two " + YEW, true);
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
    answer("three " + YEW, true);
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
    answer("three " + YEW, true);
    finish(three);
    answer("two " + YEW, false);
    answer("one " + YEW, false);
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
      question("one " + YEW).beforeReply = one.session()::close;
      return null;
    });

    answer("one " + YEW, false);
    awaitAsked("two " + YEW);
    assertEquals(Map.of(SAVED, true), saved());
    answer("two " + YEW, true);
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
    var gated = new ExtensionConsent(state().resolve("extension-consent"), tasks::add);
    var one = open("one", gated, YEW);
    next(tasks).run();
    awaitAsked("one " + YEW);
    var two = open("two", YEW, SAVED);
    awaitLoaded(two, SAVED);

    answer("one " + YEW, allowed);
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
    var gated = new ExtensionConsent(state().resolve("extension-consent"), tasks::add);
    var one = open("one", gated, YEW);
    next(tasks).run();
    awaitAsked("one " + YEW);
    answer("one " + YEW, true);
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
      question("one " + YEW).beforeReply =
          () -> {
            throw new IllegalStateException("Could not show the question");
          };
      return null;
    });

    answer("one " + YEW, true);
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
    answer("three " + YEW, true);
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
    answer("one " + ASH, true);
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

  private Window open(String title, String... extensions) throws Exception {
    return open(title, new ExtensionConsent(state().resolve("extension-consent")), extensions);
  }

  private Window open(String title, ExtensionConsent consent, String... extensions)
      throws Exception {
    Path site = site(title, extensions);
    List<Notice> notices = new ArrayList<>();
    List<Notice> invalidated = new ArrayList<>();
    var window =
        edt(() -> {
          var session =
              new ExtensionSession(
                  site,
                  state(),
                  host(site, notices::add),
                  prompt(title),
                  notices::add,
                  invalidated::add,
                  consent);
          session.start();
          return new Window(site, session, notices, invalidated);
        });
    windows.add(window);
    return window;
  }

  private Path state() {
    return temporary.resolve("state");
  }

  private BiPredicate<String, String> prompt(String title) {
    return (name, fingerprint) -> {
      String key = title + " " + name;
      asked.add(key);
      var question = question(key);
      question.held.ask();
      question.beforeReply.run();
      question.returned = true;
      return question.reply;
    };
  }

  private Question question(String key) {
    return questions.computeIfAbsent(key, unused -> new Question());
  }

  private void awaitAsked(String key) throws Exception {
    question(key).held.awaitOpen();
  }

  private void answer(String key, boolean allowed) throws Exception {
    edt(() -> {
      question(key).reply = allowed;
      return null;
    });
    question(key).held.answer();
  }

  // Whatever the window does with a reply before it next asks has happened by the time this
  // returns.
  private void awaitReturned(String key) throws Exception {
    await(key + " did not return", () -> question(key).returned);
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
    if (extension.equals(SAVED)) {
      var decisions = Files.createDirectories(state().resolve("extension-consent"));
      Files.writeString(decisions.resolve(digest + ".decision"), "allowed\n");
    }
    return digest;
  }

  private static ExtensionSession.Host host(Path site, Consumer<Notice> notices) {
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

      public void stopped(ExtensionSession.LoadedModule module) {}

      public void loadNotices(List<Notice> messages) {
        messages.forEach(notices);
      }
    };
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
