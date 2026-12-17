package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.AccessibleTreeProbe;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineCheck;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The Engine page of Settings, driven through its buttons with real engines (shell scripts) and
/// the page's own change and check events.
class EnginePageTest {
  @TempDir Path directory;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private Engine engine(String name, String body) throws IOException {
    var folder = directory.resolve(name);
    Files.createDirectories(folder);
    var program = folder.resolve("ae");
    Files.writeString(program, "#!/bin/sh\n" + body + "\n");
    program.toFile().setExecutable(true);
    Files.writeString(
        folder.resolve("candidate.json"),
        "{\"source_revision\": \"" + name.repeat(12).substring(0, 12) + "\"}");
    return Engine.of(program);
  }

  private Engine ready(String name) throws IOException {
    return engine(name, "echo 'Usage: ae [--json] COMMAND'");
  }

  @Test
  void aWorkingEngineShowsItsPathItsVersionAndReady() throws Exception {
    var engine = ready("runtime");
    onEdt(() -> {
      var choice = new Choice(engine);
      var page = open(choice, new Context());
      assertEquals(engine.executable().toString(), text(page, "engineSettingsPath"));
      assertEquals("Build runtimeru", text(page, "engineSettingsVersion"));
      assertEquals("Ready", text(page, "engineSettingsState"));
      assertFalse(named(page, "engineSettingsFix", Prose.class).isVisible());
      assertFalse(named(page, "engineSettingsRetry", JButton.class).isVisible());
      assertEquals(List.of(engine), choice.checked);
    });
  }

  @Test
  void theFirstVisitExposesNoEmptyRefusalToAScreenReader() throws Exception {
    var engine = ready("runtime");
    onEdt(() -> {
      var page = open(new Choice(engine), new Context());
      var refusal = named(page, "engineSettingsRefusal", Prose.class);
      assertEquals("", refusal.getText(), "Nothing has been refused on a first visit.");
      var heard = AccessibleTreeProbe.heard(page.panel());
      assertFalse(
          heard.stream().anyMatch(text -> text.contains("Engine not chosen")),
          () -> "An empty field named for a refusal that has not happened: " + heard);
      // The refusal is named for what it says once it says something.
      refusal.setText("The file is not an engine.");
      assertEquals("Engine not chosen", refusal.getAccessibleContext().getAccessibleName());
    });
  }

  @Test
  void theCheckShowsAsCheckingUntilTheEngineAnswers() throws Exception {
    var engine = ready("runtime");
    onEdt(() -> {
      var choice = new Choice(engine);
      choice.hold = true;
      var page = open(choice, new Context());
      assertEquals("Checking the engine…", text(page, "engineSettingsState"));
      assertEquals("Checking…", text(page, "engineSettingsVersion"));

      choice.answer(EngineCheck.run(engine));

      assertEquals("Ready", text(page, "engineSettingsState"));
    });
  }

  @Test
  void aProblemNamesTheFixKeepsTheExactOutputAndCanBeRetried() throws Exception {
    var broken = engine("broken", "echo 'no runtime' >&2\nexit 3");
    onEdt(() -> {
      var choice = new Choice(broken);
      var page = open(choice, new Context());
      assertEquals(
          "The program stopped with an error when Studio asked it for help.",
          text(page, "engineSettingsState"));
      var fix = named(page, "engineSettingsFix", Prose.class);
      assertTrue(fix.isVisible());
      assertEquals("Choose the ae program of an installed engine.", fix.getText());
      assertNotNull(find(page, "engineSettingsProblemOutput"));
      var retry = named(page, "engineSettingsRetry", JButton.class);
      assertTrue(retry.isVisible());

      retry.doClick();

      assertEquals(List.of(broken, broken), choice.checked);
    });
  }

  @Test
  void choosingOpensThePanelAtTheCurrentEnginesFolderAndChecksTheNewChoice() throws Exception {
    var first = ready("first");
    var second = ready("second");
    onEdt(() -> {
      var choice = new Choice(first);
      var page = open(choice, new Context());
      var starts = new ArrayList<Path>();
      page.engine()
          .picker((owner, start) -> {
            starts.add(start);
            return Optional.of(second.executable());
          });

      named(page, "engineSettingsChoose", JButton.class).doClick();

      assertEquals(List.of(first.executable().getParent()), starts);
      assertEquals(second, choice.current);
      assertEquals(second.executable().toString(), text(page, "engineSettingsPath"));
      assertEquals("Ready", text(page, "engineSettingsState"));
      assertEquals(List.of(first, second), choice.checked);
    });
  }

  @Test
  void somethingThatIsNotAnEngineIsRefusedInPlaceAndTheEngineStays() throws Exception {
    var engine = ready("runtime");
    onEdt(() -> {
      var choice = new Choice(engine);
      choice.refusal = "There is no ae file in /somewhere.";
      var page = open(choice, new Context());
      page.engine().picker((owner, start) -> Optional.of(Path.of("/somewhere")));

      named(page, "engineSettingsChoose", JButton.class).doClick();

      var refusal = named(page, "engineSettingsRefusal", Prose.class);
      assertTrue(refusal.isVisible());
      assertEquals(
          "There is no ae file in /somewhere. Studio is still using " + engine.executable() + ".",
          refusal.getText());
      assertEquals(engine, choice.current);
      assertEquals("Ready", text(page, "engineSettingsState"));
    });
  }

  @Test
  void theEngineStudioFoundIsOfferedOnlyWhenItIsNotTheOneInUse() throws Exception {
    var chosen = ready("chosen");
    var found = ready("found");
    onEdt(() -> {
      var choice = new Choice(chosen);
      choice.installed = Optional.of(found);
      var page = open(choice, new Context());
      var use = named(page, "engineSettingsUseFound", JButton.class);
      assertTrue(use.isVisible());
      assertEquals("Use the engine Studio found", use.getText());
      assertEquals(
          "Studio found an engine at " + found.executable() + ".",
          text(page, "engineSettingsFound"));

      use.doClick();

      assertEquals(found, choice.current);
      assertFalse(use.isVisible(), "nothing left to offer once it is the one in use");
      assertEquals(found.executable().toString(), text(page, "engineSettingsPath"));
      assertEquals("Ready", text(page, "engineSettingsState"));
    });
  }

  @Test
  void whenStudioFoundTheEngineInUseThereIsNothingToOffer() throws Exception {
    var engine = ready("runtime");
    onEdt(() -> {
      var choice = new Choice(engine);
      choice.installed = Optional.of(engine);
      var page = open(choice, new Context());
      assertFalse(named(page, "engineSettingsUseFound", JButton.class).isVisible());
      assertFalse(named(page, "engineSettingsFound", Prose.class).isVisible());
    });
  }

  @Test
  void withoutAnEngineThePageSaysSoAndOffersChoosing() throws Exception {
    onEdt(() -> {
      var choice = new Choice(null);
      var page = open(choice, new Context());
      assertEquals("No engine yet.", text(page, "engineSettingsState"));
      assertEquals(
          "Choose the ae program of an installed engine.", text(page, "engineSettingsFix"));
      assertTrue(Buttons.acts(named(page, "engineSettingsChoose", JButton.class)));

      choice.searching = true;
      choice.changed();

      assertEquals("Looking for the engine…", text(page, "engineSettingsState"));
      assertFalse(named(page, "engineSettingsFix", Prose.class).isVisible());
    });
  }

  @Test
  void theDemoRunsNoEngineAndSaysThereIsNothingToChoose() throws Exception {
    onEdt(() -> {
      var context = new Context();
      context.demo = true;
      var page = open(new Choice(null), context);
      assertTrue(text(page, "engineSettingsState").startsWith("This demo uses recorded"));
      var choose = named(page, "engineSettingsChoose", JButton.class);
      BlockedButtons.assertInert(choose);
      assertEquals("The demo uses recorded replies and runs no engine.", choose.getToolTipText());
    });
  }

  @Test
  void aChoiceThatCannotBeSavedExplainsWhyChoosingIsOff() throws Exception {
    onEdt(() -> {
      var context = new Context();
      context.unavailable = "Studio can’t save an engine choice without its settings folder.";
      var page = open(new Choice(null), context);
      var choose = named(page, "engineSettingsChoose", JButton.class);
      BlockedButtons.assertInert(choose);
      assertEquals(context.unavailable, choose.getToolTipText());
    });
  }

  @Test
  void aSaveProblemShowsWithRetryAndRetryAsksTheEngineToSaveAgain() throws Exception {
    var engine = ready("runtime");
    onEdt(() -> {
      var choice = new Choice(engine);
      var page = open(choice, new Context());
      assertFalse(named(page, "engineSettingsSaveProblem", Prose.class).isVisible());

      choice.saveProblem = Optional.of("Studio couldn’t save your engine choice.");
      choice.changed();

      var problem = named(page, "engineSettingsSaveProblem", Prose.class);
      assertTrue(problem.isVisible());
      assertEquals("Studio couldn’t save your engine choice.", problem.getText());
      named(page, "engineSettingsRetrySave", JButton.class).doClick();
      assertEquals(1, choice.saveRetries);
    });
  }

  @Test
  void theEngineIsCheckedAgainEachTimeSettingsOpensAndNoLongerFollowedAfterClosing()
      throws Exception {
    var engine = ready("runtime");
    onEdt(() -> {
      var choice = new Choice(engine);
      var panel = SettingsDialog.createPanel(new Context(), choice, () -> null);
      panel.addNotify();
      panel.removeNotify();
      assertEquals(0, choice.listeners.size());
      panel.addNotify();
      assertEquals(2, choice.checked.size());
      assertEquals(1, choice.listeners.size());
      panel.removeNotify();
    });
  }

  @Test
  void choosingTheEngineAlreadyInUseChecksItAgain() throws Exception {
    var engine = ready("runtime");
    onEdt(() -> {
      var choice = new Choice(engine);
      var page = open(choice, new Context());
      page.engine().picker((owner, start) -> Optional.of(engine.executable()));

      named(page, "engineSettingsChoose", JButton.class).doClick();

      assertEquals(List.of(engine, engine), choice.checked);
      assertEquals("Ready", text(page, "engineSettingsState"));
    });
  }

  // ---

  private static EnginePageFixture open(Choice choice, Context context) {
    var panel = SettingsDialog.createPanel(context, choice, () -> null);
    panel.select(SettingsDialog.Page.ENGINE);
    panel.addNotify();
    return new EnginePageFixture(panel);
  }

  /// The panel and its Engine page, so a test reads what a builder reads.
  private record EnginePageFixture(SettingsDialog.SettingsPanel panel) {
    EnginePage engine() {
      return panel.engine();
    }
  }

  private static String text(EnginePageFixture page, String name) {
    return named(page, name, Prose.class).getText();
  }

  private static <T extends Component> T named(EnginePageFixture page, String name, Class<T> type) {
    return type.cast(find(page, name));
  }

  private static Component find(EnginePageFixture page, String name) {
    return find(page.panel(), name);
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void onEdt(Runnable body) throws Exception {
    var failure = new Throwable[1];
    SwingUtilities.invokeAndWait(() -> {
      try {
        body.run();
      } catch (Throwable thrown) {
        failure[0] = thrown;
      }
    });
    if (failure[0] instanceof Error error) throw error;
    if (failure[0] instanceof Exception exception) throw exception;
    assertNull(failure[0]);
  }

  /// An engine choice whose checks run the real engine, held back when a test wants to look at the
  /// page while the check is running.
  private static final class Choice implements EngineChoice {
    Engine current;
    boolean searching;
    boolean hold;
    String refusal;
    int saveRetries;
    Optional<Engine> installed = Optional.empty();
    Optional<String> saveProblem = Optional.empty();
    final List<Engine> checked = new ArrayList<>();
    final List<Runnable> listeners = new ArrayList<>();
    private Consumer<EngineCheck.Result> pending;

    Choice(Engine current) {
      this.current = current;
    }

    void answer(EngineCheck.Result result) {
      pending.accept(result);
    }

    void changed() {
      new ArrayList<>(listeners).forEach(Runnable::run);
    }

    @Override
    public Optional<Engine> current() {
      return Optional.ofNullable(current);
    }

    @Override
    public boolean searching() {
      return searching;
    }

    @Override
    public void findInstalled(Consumer<Optional<Engine>> done) {
      done.accept(installed);
    }

    @Override
    public void use(Engine engine) {
      boolean same = engine.equals(current);
      current = engine;
      if (!same) changed();
    }

    @Override
    public void usePath(Path picked, Consumer<Optional<String>> done) {
      if (refusal != null) {
        done.accept(Optional.of(refusal));
        return;
      }
      use(Engine.of(picked));
      done.accept(Optional.empty());
    }

    @Override
    public void check(Engine engine, Consumer<EngineCheck.Result> done) {
      checked.add(engine);
      if (hold) pending = done;
      else done.accept(EngineCheck.run(engine));
    }

    @Override
    public Optional<String> saveProblem() {
      return saveProblem;
    }

    @Override
    public boolean retrySave() {
      saveRetries++;
      return true;
    }

    @Override
    public Runnable onChange(Runnable listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }
  }

  private static final class Context implements ActionContext {
    boolean demo;
    String unavailable;

    @Override
    public void run(String id) {}

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}

    @Override
    public boolean demo() {
      return demo;
    }

    @Override
    public String unavailableReason(String id) {
      return id.equals("language.choose-engine") ? unavailable : null;
    }

    @Override
    public Runnable onAvailabilityChanged(Runnable listener) {
      return () -> {};
    }
  }
}
