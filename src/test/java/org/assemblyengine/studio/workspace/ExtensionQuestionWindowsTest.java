package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.SecondaryLoop;
import java.awt.Toolkit;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Two windows of one Studio with the same undecided extension, asked about by the dialog Studio
/// itself shows. No test answers the prompt, so the choice travels the whole way a person's does.
/// It has to reach the other window as it is made: an event loop above the question keeps the
/// question's own call from returning, and nothing else may wait for that.
@EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
@Timeout(90)
class ExtensionQuestionWindowsTest {
  private static final String EXTENSION = "fixture.test";

  @TempDir Path temporary;

  private final List<WorkspaceFrame> frames = new ArrayList<>();
  private StudioPreferences preferences;
  private SecondaryLoop above;
  private boolean holding;

  @AfterEach
  void closeWindows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (holding) above.exit();
    });
    SwingUtilities.invokeAndWait(() -> {
      frames.forEach(WorkspaceFrame::dispose);
      for (var window : Window.getWindows()) if (window instanceof JDialog) window.dispose();
    });
    preferences.flushWrites().get(10, TimeUnit.SECONDS);
  }

  @ParameterizedTest(name = "load = {0}")
  @ValueSource(booleans = {true, false})
  void aChoiceReachesTheOtherWindowBeforeTheQuestionsOwnCallReturns(boolean load) throws Exception {
    preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    Path first = site("first");
    Path second = site("second");
    // A pin without its jar puts a notice in the second window, in the same event in which that
    // window joins the question. Nothing else it shows says that it has.
    var digest = pinned(second);
    pinMissing(second);
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));

    var one = open(first);
    await("the load question", () -> questions().size() == 1);
    var two = open(second);
    await(
        "the second window to join",
        () -> StudioDeskTest.find(two, Component.class, "extensionLoadNotice") != null);
    openAnEventLoopAboveTheQuestion();
    SwingUtilities.invokeAndWait(() -> {
      var asked = questions();
      assertEquals(1, asked.size(), "the second window does not ask as well");
      var question = asked.getFirst();
      (load ? question.primaryButton() : question.closeButton()).doClick();
    });

    await(
        "both windows to get the answer",
        () -> one.extensionSession().ready().isDone() && two.extensionSession().ready().isDone());
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(holding && insideTheQuestionsCall(), "the question's call has not returned");
      var expected = load ? List.of(EXTENSION) : List.<String>of();
      assertEquals(expected, loaded(two));
      assertEquals(expected, loaded(one));
      assertEquals(List.of(), questions());
    });
    var saved = temporary.resolve("state/extension-consent/" + digest + ".decision");
    assertEquals(load, Json.object(Json.read(saved)).get("allowed"));
  }

  // A trusted copy of the site that pins the test extension.
  private Path site(String name) throws IOException {
    var fixture = Path.of("fixtures/test-extension/site");
    var site = Files.createDirectories(temporary.toRealPath().resolve(name));
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var target = site.resolve(fixture.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    preferences.setSiteTrust(site, true);
    return site;
  }

  private static String pinned(Path site) throws IOException {
    var components = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    return ((String) components.get(EXTENSION)).substring("sha256:".length());
  }

  private static void pinMissing(Path site) throws IOException {
    var lock = new LinkedHashMap<>(Json.object(Json.read(site.resolve("ae.lock"))));
    var components = new LinkedHashMap<>(Json.object(lock.get("components")));
    components.put("fixture.missing", "sha256:" + "0".repeat(64));
    lock.put("components", components);
    Files.writeString(site.resolve("ae.lock"), Json.encode(lock));
  }

  private WorkspaceView open(Path site) throws Exception {
    var model = DemoSite.openLocal(site);
    return onEdt(() -> {
      var frame =
          new WorkspaceFrame(model, path -> {}, StudioTheme::switchTo, null, null, preferences);
      frames.add(frame);
      frame.setVisible(true);
      return (WorkspaceView) frame.getContentPane();
    });
  }

  private static List<DialogScaffold> questions() {
    return Arrays.stream(Window.getWindows())
        .filter(Window::isShowing)
        .filter(window ->
            window instanceof JDialog dialog && "Load extension".equals(dialog.getTitle()))
        .map(window -> (DialogScaffold) ((JDialog) window).getContentPane())
        .toList();
  }

  // Stands for a dialog opened later, whose event loop runs inside the question's. The question's
  // call cannot return until this loop ends.
  private void openAnEventLoopAboveTheQuestion() throws Exception {
    SwingUtilities.invokeLater(() -> {
      above = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
      holding = true;
      above.enter();
      holding = false;
    });
    SwingUtilities.invokeAndWait(() -> assertTrue(holding && insideTheQuestionsCall()));
  }

  private static boolean insideTheQuestionsCall() {
    return StackWalker.getInstance()
        .walk(stack ->
            stack.anyMatch(frame ->
                frame.getClassName().equals(ExtensionWorkspace.class.getName())
                    && frame.getMethodName().equals("ask")));
  }

  private static List<String> loaded(WorkspaceView view) {
    return view.extensionSession().loadedModules().stream().map(module -> module.name()).toList();
  }

  private static <T> T onEdt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static void await(String state, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (!onEdt(condition)) {
      if (System.nanoTime() > deadline) fail("Timed out waiting for " + state);
      Thread.sleep(20);
    }
  }
}
