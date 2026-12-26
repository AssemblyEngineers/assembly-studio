package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.accessibility.AccessibleContext;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.plaf.basic.ComboPopup;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvents;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RecoveryInspection;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.workspace.RecoveryPanelTest;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class MutationPanelTest {
  private static final Instant HISTORY_SEEN = Instant.parse("2026-07-03T18:10:00Z");

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static int compact() {
    return DialogScaffold.Width.COMPACT.pixels();
  }

  @Test
  void availabilitySubscriptionFollowsTheOpenReview() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var listeners = new ArrayList<Runnable>();
      var actions =
          new ActionContext() {
            public void run(String action) {}

            public String commandLine(String action) {
              return null;
            }

            public void status(String text) {}

            @Override
            public Runnable onAvailabilityChanged(Runnable listener) {
              listeners.add(listener);
              return () -> assertTrue(listeners.remove(listener));
            }
          };
      var panel =
          new MutationPanel(
              Path.of("/site"),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.none(),
              MutationReview::capture);
      try {
        panel.attachActions(actions);
        panel.attachActions(actions);
        assertEquals(1, listeners.size());
      } finally {
        panel.close();
        panel.close();
      }
      assertTrue(listeners.isEmpty());
    });
  }

  @Test
  void terminalPresentationShowsOnlyBoundedContractIdentifiers() {
    var terminal =
        new MutationEvents.Terminal(
            "failed",
            null,
            null,
            null,
            null,
            null,
            List.of(),
            "io",
            "private path",
            "private credential");
    var text = new StringBuilder();
    MutationEventDisplay.appendTerminal(text, terminal);
    assertTrue(text.toString().contains("Fault kind: io"));
    assertFalse(text.toString().contains("private"));
    assertFalse(text.toString().contains("record null"));
  }

  /// A component of the panel by name. The review and the run button take turns as the primary, so
  /// the one that is not in the button row is asked of the panel.
  private Component named(MutationPanel root, String name) {
    var found = named((Container) root, name);
    return found != null ? found : root.button(name);
  }

  private Component named(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = named(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void panelRequiresWorkspaceEngineBeforePreparation() throws Exception {
    var captured = new AtomicBoolean();
    var engines = WorkspaceEngine.none();
    var panel = new MutationPanel[1];
    var engine = new Engine(Path.of("/stand-in-engine/ae"));
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              Path.of("/site"),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              engines,
              (mode, selected, site, config, server, id) -> {
                captured.set(true);
                throw new AssertionError("Preparation requires an engine");
              });
      assertEquals(
          WorkspaceEngine.NO_ENGINE,
          ((JTextComponent) named(panel[0], "mutationEngine")).getText());
      assertNotNull(
          SwingUtilities.getAncestorOfClass(Disclosure.class, named(panel[0], "mutationEngine")),
          "the engine line lives inside the disclosure");
      assertTrue(named(panel[0], "mutationChooseEngine").isVisible());
      assertFalse(((JButton) named(panel[0], "mutationReview")).isEnabled());
      ((JTextField) named(panel[0], "mutationConfiguration")).setText("/config");
      ((JTextField) named(panel[0], "mutationServer")).setText("sandbox");
      ((JTextField) named(panel[0], "mutationArtifact")).setText("p-49bcd844612d72ac");
      ((JButton) named(panel[0], "mutationReview")).doClick();
      assertFalse(((JButton) named(panel[0], "mutationSubmit")).isEnabled());
      assertFalse(captured.get());
      engines.use(engine);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(((JButton) named(panel[0], "mutationReview")).isEnabled());
      assertEquals(
          engines.describe(), ((JTextComponent) named(panel[0], "mutationEngine")).getText());
      assertFalse(named(panel[0], "mutationChooseEngine").isVisible());
      assertFalse(captured.get());
      panel[0].close();
    });
  }

  @Test
  void preparationRunsOffEdtAndLateResultIsIgnored() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var offEdt = new AtomicBoolean();
    var runs = new MutationRuns();
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              Path.of("/site"),
              runs,
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(Path.of("/stand-in-engine/ae"))),
              (mode, exe, site, config, server, id) -> {
                offEdt.set(!SwingUtilities.isEventDispatchThread());
                started.countDown();
                release.await();
                return null;
              });
      ((JTextField) named(panel[0], "mutationConfiguration")).setText("/config");
      ((JTextField) named(panel[0], "mutationServer")).setText("sandbox");
      ((JTextField) named(panel[0], "mutationArtifact")).setText("p-49bcd844612d72ac");
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    assertTrue(offEdt.get());
    SwingUtilities.invokeAndWait(panel[0]::close);
    release.countDown();
    SwingUtilities.invokeAndWait(
        () -> assertFalse(((JButton) named(panel[0], "mutationSubmit")).isEnabled()));
    assertTrue(runs.history(Path.of("/site")).isEmpty());
  }

  @Test
  void closingWhilePreparingCancelsTheCaptureAndLeavesNothingRunning() throws Exception {
    var started = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              Path.of("/site"),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(Path.of("/stand-in-engine/ae"))),
              (mode, exe, site, config, server, id) -> {
                started.countDown();
                try {
                  new CountDownLatch(1).await();
                } catch (InterruptedException ex) {
                  interrupted.countDown();
                }
                return null;
              });
      ((JTextField) named(panel[0], "mutationConfiguration")).setText("/config");
      ((JTextField) named(panel[0], "mutationServer")).setText("sandbox");
      ((JTextField) named(panel[0], "mutationArtifact")).setText("p-49bcd844612d72ac");
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(panel[0]::close);
    assertTrue(interrupted.await(5, TimeUnit.SECONDS), "close cancels the preparation's worker");
    // The capture has returned; let whatever its worker queued run on the event thread.
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(named(panel[0], "mutationSubmit").isVisible(), "no review is shown");
      assertFalse(panel[0].busyDialog());
      assertTrue(named(panel[0], "mutationInputFields").isVisible());
    });
  }

  /// What each way a review can fail to be prepared says, character for character.
  @Test
  void eachPreparationFailureSaysItsOwnSentence() throws Exception {
    String general = "Review could not be prepared. Check the inputs and local files.";
    var apply = MutationReview.Mode.APPLY;
    var rollback = MutationReview.Mode.ROLLBACK;
    var expected = new LinkedHashMap<MutationReview.Failure, String>();
    expected.put(MutationReview.Failure.LINK, "Engine says link.");
    expected.put(
        MutationReview.Failure.LIMIT, "Engine says limit.\n\n" + ReviewPreparation.LIMIT_LEFT_OUT);
    expected.put(
        MutationReview.Failure.CHANGED,
        "A file changed while Studio was preparing the review. Review the command again.");
    expected.put(
        MutationReview.Failure.INVALID_CONFIGURATION,
        "Server configuration is invalid or unavailable for this operation.");
    expected.put(
        MutationReview.Failure.INVALID_ARTIFACT,
        "The selected plan or applied change could not be read. Choose another and review the"
            + " command again.");
    expected.put(
        MutationReview.Failure.LATER_STAGE,
        "A later stage is still applied. Choose that stage or roll back all completed stages.");
    expected.put(
        MutationReview.Failure.RECONCILIATION_REQUIRED,
        "Earlier records or the ownership index need repair. Inspect the site’s records before"
            + " reviewing another world command. Studio has not repaired them.");
    expected.put(
        MutationReview.Failure.INVALID_INPUT,
        "Check the paths, server name, and full plan or applied change ID.");
    expected.put(MutationReview.Failure.TOO_LARGE_FOR_SERVER, "Engine says too_large_for_server.");
    expected.put(MutationReview.Failure.UNAVAILABLE, general);
    expected.put(MutationReview.Failure.INCOMPLETE_ROLLBACK, general);
    expected.put(MutationReview.Failure.ALREADY_USED, general);
    assertEquals(MutationReview.Failure.values().length, expected.size());
    for (var entry : expected.entrySet()) {
      var failure = entry.getKey();
      var message = "Engine says " + failure.name().toLowerCase(Locale.ROOT) + ".";
      assertEquals(entry.getValue(), preparationFailure(apply, reviewException(failure, message)));
    }
    assertEquals(
        "Engine says the receipt is unreadable.",
        preparationFailure(
            rollback,
            reviewException(
                MutationReview.Failure.INVALID_ARTIFACT,
                "Engine says the receipt is unreadable.")));
    assertEquals(general, preparationFailure(apply, new IllegalStateException("not a review")));
  }

  private static MutationReview.ReviewException reviewException(
      MutationReview.Failure failure, String message) throws Exception {
    var constructor =
        MutationReview.ReviewException.class.getDeclaredConstructor(
            MutationReview.Failure.class, String.class);
    constructor.setAccessible(true);
    return constructor.newInstance(failure, message);
  }

  /// The full details a form shows when its capture throws the problem.
  private String preparationFailure(MutationReview.Mode mode, Exception problem) throws Exception {
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              Path.of("/site"),
              new MutationRuns(),
              mode,
              WorkspaceEngine.fixed(new Engine(Path.of("/stand-in-engine/ae"))),
              (selected, exe, site, config, server, id) -> {
                throw problem;
              });
      ((JTextField) named(panel[0], "mutationConfiguration")).setText("/config");
      ((JTextField) named(panel[0], "mutationServer")).setText("sandbox");
      ((JTextField) named(panel[0], "mutationArtifact"))
          .setText(mode == MutationReview.Mode.APPLY ? "p-49bcd844612d72ac" : "r-000000000001");
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      var shown = new AtomicReference<String>("");
      while (System.nanoTime() < deadline) {
        SwingUtilities.invokeAndWait(() -> {
          if (named(panel[0], "mutationSummary").isVisible())
            shown.set(commandBlock(panel[0], "mutationPreview").details().getText());
        });
        if (!shown.get().isEmpty()) return shown.get();
        Thread.sleep(10);
      }
      throw new AssertionError("timed out waiting for the failure to be shown");
    } finally {
      SwingUtilities.invokeAndWait(panel[0]::close);
    }
  }

  private record ReviewFixture(Path site, Path exe, Path config) {}

  private static ReviewFixture reviewFixture(Path temporary) throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(".ae").resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Path exe = temp.resolve("exe"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"mutation-panel-secret-token\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    return new ReviewFixture(site, exe, config);
  }

  /// The engine's plan that only releases ownership, which has no folder of cells.
  @Test
  void aPlanThatOnlyReleasesOwnershipReachesItsConfirmation(@TempDir Path temporary)
      throws Exception {
    var fixture = reviewFixture(temporary);
    String id = "p-16e763482cd5b72f";
    copyMutationFixture(
        Path.of("src/test/resources/contracts/plan-directory/co-owner-only-release/.ae/plans"),
        fixture.site().resolve(".ae/plans"));
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              fixture.site(),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(fixture.exe())),
              MutationReview::capture);
      setReviewInputs(panel[0], fixture.config());
      ((JTextField) named(panel[0], "mutationArtifact")).setText(id);
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    try {
      awaitEnabled(panel[0], "mutationSubmit");
      SwingUtilities.invokeAndWait(
          () -> assertEquals("Apply plan p-16e76348 to sandbox?", panel[0].headingText()));
    } finally {
      SwingUtilities.invokeAndWait(panel[0]::close);
    }
  }

  @Test
  void reviewNamesServersFileWhenItsParentBecomesALink(@TempDir Path temporary) throws Exception {
    var fixture = reviewFixture(temporary);
    var root = temporary.toRealPath();
    var directory = Files.createDirectory(root.resolve("configuration"));
    var file = directory.resolve("servers.json");
    Files.move(fixture.config(), file);
    var moved = root.resolve("moved-configuration");
    Files.move(directory, moved);
    Files.createSymbolicLink(directory, moved);
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              fixture.site(),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(fixture.exe())),
              MutationReview::capture);
      setReviewInputs(panel[0], file);
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    var shown = new AtomicReference<String>("");
    while (System.nanoTime() < deadline && !shown.get().contains("symbolic link")) {
      SwingUtilities.invokeAndWait(
          () -> shown.set(((JTextComponent) named(panel[0], "mutationSummary")).getText()));
      if (!shown.get().contains("symbolic link")) Thread.sleep(10);
    }
    assertTrue(shown.get().contains(file.toString()), shown.get());
    assertTrue(shown.get().contains("symbolic link"), shown.get());
    assertTrue(shown.get().contains("Choose"), shown.get());
    SwingUtilities.invokeAndWait(panel[0]::close);
  }

  /// A review that hits a limit says which and where, and keeps saying it when a change to the
  /// site's files refreshes the same server and plan choices, as Studio's caches do all the time.
  @Test
  void aReviewLimitStaysReadableThroughRefreshes(@TempDir Path temporary) throws Exception {
    var fixture = reviewFixture(temporary);
    Path deep = fixture.site();
    for (int i = 0; i < 130; i++) deep = Files.createDirectory(deep.resolve("d"));
    var panel = new MutationPanel[1];
    var defaults =
        new CommandFixture(fixture.site())
            .plans(List.of("p-49bcd844612d72ac"), "p-49bcd844612d72ac")
            .servers(fixture.config(), List.of("sandbox"), "sandbox")
            .build();
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              fixture.site(),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(fixture.exe())),
              MutationReview::capture);
      panel[0].refreshDefaults(defaults);
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    String expected = "Folders nest more than 128 deep under d/d/.";
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    var shown = new AtomicReference<String>("");
    while (System.nanoTime() < deadline && !shown.get().equals(expected)) {
      SwingUtilities.invokeAndWait(
          () -> shown.set(((JTextComponent) named(panel[0], "mutationSummary")).getText()));
      if (!shown.get().equals(expected)) Thread.sleep(10);
    }
    assertEquals(expected, shown.get());
    SwingUtilities.invokeAndWait(() -> {
      var block = commandBlock(panel[0], "mutationPreview");
      assertTrue(
          block.details().getText().contains(ReviewPreparation.LIMIT_LEFT_OUT),
          block.details().getText());
      // The review did not finish, so it does not say that Studio checked the files.
      assertFalse(block.details().getText().contains("Studio checked"), block.details().getText());
      assertTrue(
          ReviewPreparation.LIMIT_LEFT_OUT.startsWith(
              "Studio stopped before it had checked all of the site’s saved files"));
      // The folder is named first, and the next step refers to it.
      assertTrue(block.details().getText().startsWith(expected), block.details().getText());
      assertTrue(
          block
              .details()
              .getText()
              .endsWith(
                  "Move the folder named above out of the site, or the files in it that do not"
                      + " belong to the site, then review the command again."),
          block.details().getText());
      panel[0].refreshDefaults(defaults);
      var summary = named(panel[0], "mutationSummary");
      assertTrue(summary.isVisible(), "a refresh must not hide the problem");
      assertEquals(expected, ((JTextComponent) summary).getText());
      assertTrue(block.details().getText().startsWith(expected), block.details().getText());
      // Another server is a new input, so the problem goes with the review it belonged to.
      ((JTextField) named(panel[0], "mutationServer")).setText("other");
      assertFalse(named(panel[0], "mutationSummary").isVisible());
      panel[0].close();
    });
  }

  @Test
  void frozenReviewTakesFocusOnCancel(@TempDir Path temporary) throws Exception {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
    var fixture = reviewFixture(temporary);
    var panel = new MutationPanel[1];
    var waiting = new CountDownLatch(1);
    var cancelFocused = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var p =
          panel[0] =
              new MutationPanel(
                  fixture.site(),
                  new MutationRuns(),
                  MutationReview.Mode.APPLY,
                  WorkspaceEngine.fixed(new Engine(fixture.exe())),
                  MutationReview::capture);
      setReviewInputs(p, fixture.config());
      var review = (JButton) named(p, "mutationReview");
      review.addFocusListener(onFocus(waiting));
      p.closeButton().addFocusListener(onFocus(cancelFocused));
      p.initialFocus(review);
      p.show(null, "Apply");
    });
    try {
      assertTrue(
          waiting.await(5, TimeUnit.SECONDS), "Review must have focus before capture starts");
      SwingUtilities.invokeAndWait(() -> ((JButton) named(panel[0], "mutationReview")).doClick());
      assertTrue(
          cancelFocused.await(5, TimeUnit.SECONDS), "Cancel must receive focus after capture");
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel[0].closeButton().isFocusOwner());
        assertNull(panel[0].getRootPane().getDefaultButton());
        assertEquals("Cancel", panel[0].closeButton().getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel[0]::dismiss);
    }
  }

  private static FocusAdapter onFocus(CountDownLatch acquired) {
    return new FocusAdapter() {
      @Override
      public void focusGained(FocusEvent event) {
        acquired.countDown();
      }
    };
  }

  private static JLabel findLabel(Container root, String text) {
    for (Component child : root.getComponents()) {
      if (child instanceof JLabel label && text.equals(label.getText())) return label;
      if (child instanceof Container nested) {
        var match = findLabel(nested, text);
        if (match != null) return match;
      }
    }
    return null;
  }

  @Test
  void aFrozenReviewLocksTheInputsAndTheirPickersUntilEditInputs(@TempDir Path temporary)
      throws Exception {
    var fixture = reviewFixture(temporary);
    var defaults =
        new CommandFixture(fixture.site())
            .plans(List.of("p-49bcd844612d72ac"), "p-49bcd844612d72ac")
            .servers(fixture.config(), List.of("sandbox"), "sandbox")
            .build();
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              fixture.site(),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(fixture.exe())),
              MutationReview::capture);
      panel[0].refreshDefaults(defaults);
      assertInputsEnabled(panel[0], true);
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      var ready = new AtomicBoolean();
      while (System.nanoTime() < deadline && !ready.get()) {
        SwingUtilities.invokeAndWait(
            () -> ready.set(((JButton) named(panel[0], "mutationEdit")).isEnabled()));
        if (!ready.get()) Thread.sleep(10);
      }
      assertTrue(ready.get(), "the review was not shown");
      SwingUtilities.invokeAndWait(() -> {
        assertInputsEnabled(panel[0], false);
        ((JButton) named(panel[0], "mutationEdit")).doClick();
        assertInputsEnabled(panel[0], true);
      });
    } finally {
      SwingUtilities.invokeAndWait(panel[0]::close);
    }
  }

  private void assertInputsEnabled(MutationPanel panel, boolean enabled) {
    for (var name : List.of("mutationConfiguration", "mutationServer", "mutationArtifact"))
      assertEquals(enabled, named(panel, name).isEnabled(), name);
    var pickers = new ArrayList<Component>();
    var pending = new ArrayList<Component>(List.of(panel));
    while (!pending.isEmpty()) {
      var next = pending.removeLast();
      if (next.getName() != null
          && next.getName().startsWith("mutation")
          && next.getName().endsWith("Picker")) pickers.add(next);
      if (next instanceof Container nested) pending.addAll(List.of(nested.getComponents()));
    }
    assertFalse(pickers.isEmpty(), "the site's choices are offered in pickers");
    for (var picker : pickers) assertEquals(enabled, picker.isEnabled(), picker.getName());
  }

  private void setReviewInputs(MutationPanel panel, Path config) {
    ((JTextField) named(panel, "mutationConfiguration")).setText(config.toString());
    ((JTextField) named(panel, "mutationServer")).setText("sandbox");
    ((JTextField) named(panel, "mutationArtifact")).setText("p-49bcd844612d72ac");
  }

  /// Apply review explains snapshot staleness beside the snapshot it names, as the Plan pane does.
  @Test
  void theApplyReviewSaysWhyThePlanIsOutOfDate(@TempDir Path temporary) throws Exception {
    var fixture = reviewFixture(temporary);
    String id = "p-49bcd844612d72ac";
    String older = "This plan was made from an older world snapshot than the site uses now.";
    var said = new String[] {older};
    String version = PlanInspection.inspect(fixture.site(), id).version();
    assertNotNull(version);
    var catalogVersion = new String[] {version};
    var asked = new ArrayList<CommandTarget>();
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              fixture.site(),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(fixture.exe())),
              MutationReview::capture);
      panel[0].planNotice(plan -> {
        asked.add(plan);
        return plan.changed(catalogVersion[0]) ? "" : said[0];
      });
      setReviewInputs(panel[0], fixture.config());
      var selected = (JTextArea) named(panel[0], "mutationSelectedPlanNotice");
      assertTrue(selected.isVisible());
      assertEquals(older, selected.getText());
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    awaitEnabled(panel[0], "mutationEdit");
    screenshots(panel[0], "review-out-of-date");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(new CommandTarget(fixture.site(), id, version), asked.getLast());
      var line = (JTextArea) named(panel[0], "mutationPlanOutOfDate");
      assertNotNull(line);
      assertEquals(older, line.getText());
      assertEquals(line.getPreferredSize().height, line.getHeight(), "the line is whole");
      var recorded = (JTextArea) findLabel(panel[0], "World snapshot").getLabelFor();
      assertTrue(line.getY() >= recorded.getY() + recorded.getHeight(), "under the snapshot");
      assertEquals(recorded.getX(), line.getX());
      // The command is still frozen while the comparison is reread.
      said[0] = PlanDesignMatch.CHECKING.note();
      panel[0].siteInputsMayHaveChanged();
      assertEquals(said[0], line.getText());
      assertTrue(((JButton) named(panel[0], "mutationEdit")).isEnabled());
      // The same plan ID can point to replacement manifest bytes in the catalog.
      catalogVersion[0] = "sha256:" + "0".repeat(64);
      panel[0].siteInputsMayHaveChanged();
      assertFalse(line.isVisible());
      assertEquals(version, asked.getLast().version());
      assertTrue(((JButton) named(panel[0], "mutationEdit")).isEnabled());
      panel[0].close();
    });
  }

  /// The review names the snapshot the plan's manifest records. When Create plan has since given
  /// the same plan for the snapshot the site uses, the review says so under it, in the words the
  /// Plan pane uses, and a review of a plan nothing was confirmed for has no such line.
  @Test
  void theApplyReviewSaysAConfirmationUnderTheRecordedSnapshot(@TempDir Path temporary)
      throws Exception {
    var fixture = reviewFixture(temporary);
    String confirmation =
        "Confirmed "
            + Dates.format(Instant.now())
            + ": Create plan gave this same plan for the world snapshot the site used when this"
            + " review was made.";
    var asked = new ArrayList<String>();
    var said = new String[] {confirmation};
    var uses = new CommandFlow.Inputs[] {new CommandFlow.Inputs("a".repeat(64), null)};
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              fixture.site(),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(fixture.exe())),
              MutationReview::capture);
      panel[0].planConfirmation(plan -> {
        asked.add(plan.id());
        return said[0];
      });
      panel[0].siteUses(() -> uses[0]);
      setReviewInputs(panel[0], fixture.config());
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    awaitEnabled(panel[0], "mutationEdit");
    screenshots(panel[0], "review-confirmed");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of("p-49bcd844612d72ac"), asked);
      var line = (JTextArea) named(panel[0], "mutationPlanConfirmation");
      assertNotNull(line);
      assertEquals(confirmation, line.getText());
      assertTrue(line.isShowing() || line.getWidth() > 0);
      assertEquals(line.getPreferredSize().height, line.getHeight(), "the line is whole");
      var snapshot = findLabel(panel[0], "World snapshot");
      var recorded = (JTextArea) snapshot.getLabelFor();
      assertTrue(recorded.getText().startsWith("File modified "), recorded.getText());
      assertTrue(
          line.getY() >= recorded.getY() + recorded.getHeight(),
          "under the snapshot the manifest records");
      assertEquals(recorded.getX(), line.getX());
      // Reviewed again with nothing confirmed, the line is gone.
      said[0] = "";
      ((JButton) named(panel[0], "mutationEdit")).doClick();
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    awaitEnabled(panel[0], "mutationEdit");
    SwingUtilities.invokeAndWait(() -> {
      assertNull(named(panel[0], "mutationPlanConfirmation"));

      // Told that the site's inputs may have changed when they have not, the review stays.
      panel[0].siteInputsMayHaveChanged();
      assertTrue(((JButton) named(panel[0], "mutationEdit")).isEnabled());
      assertNotNull(findLabel(panel[0], "World snapshot"));
      // A fetch lands and the site uses another snapshot: the review names the world
      // snapshot, so it ends, and says what moved rather than that a file changed.
      uses[0] = new CommandFlow.Inputs("b".repeat(64), null);
      panel[0].siteInputsMayHaveChanged();
      assertEquals(
          MutationPanel.INPUTS_MOVED,
          ((JTextComponent) named(panel[0], "mutationSummary")).getText());
      var submit = named(panel[0], "mutationSubmit");
      assertTrue(submit == null || !submit.isVisible(), "the review is gone");
      assertTrue(((JButton) named(panel[0], "mutationReview")).isEnabled());
      panel[0].close();
    });
  }

  /// Apply review identifies the earlier Apply and the receipt and date of the Roll back that undid
  /// it.
  @Test
  void theApplyReviewNamesTheEarlierApplyARollBackUndid(@TempDir Path temporary) throws Exception {
    reviewsARolledBackApply(temporary, false);
  }

  @Test
  void aDoneRollBackNamingAnApplyStillMarkedDoneCountsAsRollingItBack(@TempDir Path temporary)
      throws Exception {
    reviewsARolledBackApply(temporary, true);
  }

  private void reviewsARolledBackApply(Path temporary, boolean applyStillDone) throws Exception {
    var fixture = reviewFixture(temporary);
    // The rolled back store, with the ownership index the engine leaves after it.
    Path records = Path.of("src/test/resources/ownership-index/unmerged");
    try (var paths = Files.walk(records)) {
      for (Path path : paths.toList()) {
        if (path.equals(records)) continue;
        Path target = fixture.site().resolve(records.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    if (applyStillDone) {
      // The engine marks the Apply rolled back after the rollback is done, so a store it stopped
      // in between has a done rollback naming an Apply that is still done.
      Path apply = fixture.site().resolve("receipts/r-000000000001/receipt.json");
      String json = Files.readString(apply);
      assertTrue(json.contains("\"state\":\"rolled_back\""));
      Files.writeString(apply, json.replace("\"state\":\"rolled_back\"", "\"state\":\"done\""));
    }
    var dated = new ArrayList<String>();
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              fixture.site(),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(fixture.exe())),
              MutationReview::capture);
      panel[0].receiptDate((receipt, modified) -> {
        dated.add(receipt + (modified == null ? " undated" : " dated"));
        return "Seen by Studio 10 Dec 2026, 14:09";
      });
      setReviewInputs(panel[0], fixture.config());
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    awaitEnabled(panel[0], "mutationEdit");
    if (!applyStillDone) screenshots(panel[0], "review-rolled-back");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of("r-000000000002 dated"), dated);
      var earlier = findLabel(panel[0], "Earlier apply");
      assertNotNull(earlier);
      assertEquals(
          "Apply r-1 was rolled back by r-2, seen by Studio 10 Dec 2026, 14:09.",
          ((JTextArea) earlier.getLabelFor()).getText());
      panel[0].close();
    });
  }

  private void awaitEnabled(MutationPanel panel, String name) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    var ready = new AtomicBoolean();
    while (System.nanoTime() < deadline && !ready.get()) {
      SwingUtilities.invokeAndWait(() -> ready.set(((JButton) named(panel, name)).isEnabled()));
      if (!ready.get()) Thread.sleep(10);
    }
    var said = new String[1];
    if (!ready.get())
      SwingUtilities.invokeAndWait(
          () -> said[0] = ((JTextComponent) named(panel, "mutationSummary")).getText());
    assertTrue(ready.get(), name + " was never enabled: " + said[0]);
  }

  @Test
  void reviewRequiresFreshAcknowledgementAndEditingInvalidates(@TempDir Path temporary)
      throws Exception {
    var fixture = reviewFixture(temporary);
    // Only a server that is not a sandbox asks for the acknowledgement.
    Files.writeString(
        fixture.config(),
        Files.readString(fixture.config()).replace("\"sandbox\":true", "\"sandbox\":false"));
    Path site = fixture.site(), exe = fixture.exe();
    var focusRequests = new ArrayList<JButton>();
    var captured = new CountDownLatch(1);
    var releaseReview = new CountDownLatch(1);
    var panel = new MutationPanel[1];
    var runs = new MutationRuns();
    var engines = WorkspaceEngine.fixed(new Engine(exe));
    var reviewedAgain = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              site,
              runs,
              MutationReview.Mode.APPLY,
              engines,
              (m, e, s, c, n, id) -> {
                captured.countDown();
                releaseReview.await();
                return MutationReview.capture(m, e, s, c, n, id);
              },
              focusRequests::add);
      setReviewInputs(panel[0], fixture.config());
      var ack = (JCheckBox) named(panel[0], "mutationAcknowledgement");
      assertFalse(ack.isEnabled());
      ack.doClick();
      assertFalse(ack.isSelected());
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    assertTrue(captured.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      var ack = (JCheckBox) named(panel[0], "mutationAcknowledgement");
      assertFalse(ack.isEnabled());
      ack.doClick();
      assertFalse(ack.isSelected());
      assertFalse(((JButton) named(panel[0], "mutationSubmit")).isEnabled());
    });
    releaseReview.countDown();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var ready = new AtomicBoolean();
      SwingUtilities.invokeAndWait(
          () -> ready.set(((JButton) named(panel[0], "mutationEdit")).isEnabled()));
      if (ready.get()) break;
      Thread.sleep(10);
    }
    screenshots(panel[0], "review");
    // The same review with the exact facts and commands open, so that state stays covered.
    SwingUtilities.invokeAndWait(() -> unfold(panel[0], "mutationExact"));
    screenshots(panel[0], "review-command-open");
    SwingUtilities.invokeAndWait(
        () -> ((AbstractButton) named(panel[0], "mutationExact")).doClick());
    SwingUtilities.invokeAndWait(() -> {
      assertFrozenReviewLayout(panel[0], exe, focusRequests);
      assertFalse(((JButton) named(panel[0], "mutationSubmit")).isEnabled());
      assertTrue(((JCheckBox) named(panel[0], "mutationAcknowledgement")).isEnabled());
      assertFalse(((JCheckBox) named(panel[0], "mutationAcknowledgement")).isSelected());
      assertFalse(((JButton) named(panel[0], "mutationSubmit")).isFocusOwner());
      ((JCheckBox) named(panel[0], "mutationAcknowledgement")).doClick();
      assertEquals(List.of(panel[0].closeButton()), focusRequests, "refreshes do not steal focus");
      assertTrue(((JButton) named(panel[0], "mutationSubmit")).isEnabled());
      assertTrue(runs.history(site).isEmpty());
      editAndReviewAgain(panel[0], reviewedAgain);
    });
    assertTrue(reviewedAgain.await(5, TimeUnit.SECONDS));
    replaceEngineInvalidatesReview(panel[0], engines, exe, runs, site);
  }

  private void assertFrozenReviewLayout(
      MutationPanel panel, Path exe, List<JButton> focusRequests) {
    assertTrue(((JButton) named(panel, "mutationEdit")).isEnabled());
    var inputs = named(panel, "mutationInputFields");
    assertFalse(inputs.isVisible());
    var details = (JTextArea) named(panel, "mutationArguments");
    assertTrue(details.getText().contains("Executable: "));
    assertTrue(details.getText().contains(exe.toString()));
    assertTrue(details.getText().contains("Environment: "));
    assertTrue(details.getText().contains("apply"));
    assertTrue(details.getText().contains("p-49bcd844612d72ac"));
    assertFalse(details.getText().contains("mutation-panel-secret-token"));
    var disclosure = (AbstractButton) named(panel, "mutationDetails");
    assertFalse(disclosure.isSelected());
    // ASS-113: the review says what happens before it shows a command, and the command waits.
    assertEquals("Apply plan p-49bcd844 to sandbox?", panel.headingText());
    var effect = (JTextComponent) named(panel, "mutationEffect");
    assertTrue(effect.getText().startsWith("Changes "), effect.getText());
    assertTrue(effect.getText().contains(" in minecraft:overworld"), effect.getText());
    var commandArea = named(panel, "mutationPreview");
    assertFalse(visibleIn(panel, commandArea), "the command starts folded");
    var exact = (AbstractButton) named(panel, "mutationExact");
    assertFalse(exact.isSelected());
    exact.doClick();
    assertTrue(visibleIn(panel, commandArea), "one toggle shows the exact command");
    assertFalse(named(panel, "mutationToggle").isVisible());
    var dimension = findLabel(panel, "Recorded dimension");
    assertNotNull(dimension);
    assertEquals("minecraft:overworld", ((JTextArea) dimension.getLabelFor()).getText());
    assertTrue(visibleIn(panel, dimension));
    ((JButton) named(panel, "mutationFullCommand")).doClick();
    disclosure.doClick();
    var preview = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, details);
    assertSame(named(panel, "mutationSubmit"), panel.primaryButton());
    assertNull(panel.defaultButton(), "Return must not submit or dismiss the review");
    assertEquals("Cancel", panel.closeButton().getText());
    assertEquals(List.of(panel.closeButton()), focusRequests);
    for (var size : List.of(new Dimension(compact(), 800), new Dimension(compact(), 640))) {
      panel.setSize(size);
      layoutAll(panel);
      assertTrue(dimension.getWidth() > 0);
      assertTrue(
          preview.getHeight()
              >= Math.min(8, details.getLineCount())
                  * details.getFontMetrics(details.getFont()).getHeight(),
          preview.getHeight()
              + " lines "
              + details.getLineCount()
              + " visible "
              + details.isShowing()
              + " "
              + preview.getParent());
      var ackBounds =
          SwingUtilities.convertRectangle(
              named(panel, "mutationAcknowledgement").getParent(),
              named(panel, "mutationAcknowledgement").getBounds(),
              panel);
      assertTrue(ackBounds.y + ackBounds.height <= panel.getHeight());
    }
  }

  private void editAndReviewAgain(MutationPanel panel, CountDownLatch reviewedAgain) {
    ((JButton) named(panel, "mutationEdit")).doClick();
    assertFalse(((JCheckBox) named(panel, "mutationAcknowledgement")).isSelected());
    assertFalse(((JCheckBox) named(panel, "mutationAcknowledgement")).isEnabled());
    assertTrue(named(panel, "mutationInputFields").isVisible());
    ((JTextField) named(panel, "mutationArtifact")).setText("different");
    assertFalse(((JButton) named(panel, "mutationSubmit")).isEnabled());
    var ack = (JCheckBox) named(panel, "mutationAcknowledgement");
    ack.addPropertyChangeListener(
        "enabled",
        event -> {
          if (Boolean.TRUE.equals(event.getNewValue())) reviewedAgain.countDown();
        });
    ((JTextField) named(panel, "mutationArtifact")).setText("p-49bcd844612d72ac");
    ((JButton) named(panel, "mutationReview")).doClick();
  }

  private void replaceEngineInvalidatesReview(
      MutationPanel panel, WorkspaceEngine engines, Path exe, MutationRuns runs, Path site)
      throws Exception {
    Path replacement = exe.resolveSibling("replacement-ae");
    Files.writeString(replacement, "replacement stand-in engine");
    assertTrue(replacement.toFile().setExecutable(true));
    SwingUtilities.invokeAndWait(() -> {
      var ack = (JCheckBox) named(panel, "mutationAcknowledgement");
      assertFalse(ack.isSelected());
      assertFalse(((JButton) named(panel, "mutationSubmit")).isEnabled());
      ack.doClick();
      assertTrue(((JButton) named(panel, "mutationSubmit")).isEnabled());
      engines.use(new Engine(replacement));
    });
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(((JCheckBox) named(panel, "mutationAcknowledgement")).isSelected());
      assertFalse(((JCheckBox) named(panel, "mutationAcknowledgement")).isEnabled());
      assertFalse(((JButton) named(panel, "mutationSubmit")).isEnabled());
      assertTrue(named(panel, "mutationInputFields").isVisible());
      assertTrue(
          ((JTextComponent) named(panel, "mutationEngine"))
              .getText()
              .contains(replacement.toString()));
      assertTrue(runs.history(site).isEmpty());
      panel.close();
    });
  }

  @Test
  void closingDetachesAndReopeningShowsOwnerHistory(@TempDir Path temporary) throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    copyMutationFixture(source, site.resolve(".ae"));
    Path exe = temp.resolve("exe"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"private\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var cancelled = new AtomicBoolean();
    var runs = detachedFailureRuns(started, release, cancelled);
    submitAndDetach(site, config, exe, runs);
    assertTrue(started.await(5, TimeUnit.SECONDS));
    assertFalse(cancelled.get());
    assertEquals(1, runs.history(site).size());
    assertTrue(runs.active(site));
    var reopened = openApplyHistory(site, exe, runs);
    awaitHistory(reopened, 1);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(((JTextArea) named(reopened, "mutationArguments")).getText().contains("Running"));
      reopened.close();
    });
    release.countDown();
    runs.history(site).get(0).completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    var secondReview =
        MutationReview.capture(
            MutationReview.Mode.APPLY,
            new Engine(exe),
            site,
            config,
            "sandbox",
            "p-49bcd844612d72ac");
    var secondRun = runs.submit(secondReview);
    secondRun.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    Path alias = Files.createSymbolicLink(temp.resolve("site-alias"), site);
    var resultPanel = openApplyHistory(alias, exe, runs);
    awaitHistory(resultPanel, 2);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(named(resultPanel, "mutationInputFields").isVisible());
      assertFalse(named(resultPanel, "mutationSummary").isVisible());
      var history = (JComboBox<?>) named(resultPanel, "mutationHistory");
      history.setSelectedIndex(0);
      ((JButton) named(resultPanel, "mutationRefreshHistory")).doClick();
    });
    awaitHistory(resultPanel, 2);
    assertReopenedResult(resultPanel, runs.history(site).get(0));
  }

  @Test
  void aRunThatFinishesAfterTheFormClosedStartsNoHistoryRead(@TempDir Path temporary)
      throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    copyMutationFixture(
        Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    Path exe = temp.resolve("exe"), config = temp.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"private\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    // A history read resolves the site on a worker; other resolutions happen elsewhere.
    var historyReads = new AtomicInteger();
    var ownership =
        new SiteCommandOwnership(path -> {
          if (!SwingUtilities.isEventDispatchThread()
              && Thread.currentThread().getName().startsWith("SwingWorker"))
            historyReads.incrementAndGet();
          return path.toRealPath();
        });
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var runs =
        MutationTestRuns.create(
            ownership,
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    started.countDown();
                    try {
                      release.await();
                    } catch (InterruptedException e) {
                      Thread.currentThread().interrupt();
                    }
                    return new ProcessRunner.Nonzero(
                        1,
                        RecoveryPanelTest.stagedRefusal(),
                        "private credential",
                        ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            Duration.ofMinutes(1));
    try {
      submitAndDetach(site, config, exe, runs);
      assertTrue(started.await(5, TimeUnit.SECONDS));
      var panel = openApplyHistory(site, exe, runs);
      awaitHistory(panel, 1);
      SwingUtilities.invokeAndWait(panel::close);
      int before = historyReads.get();
      long readsBefore = readsStarted(panel);
      // The run tells completion listeners only after it has completed its completion stage, so
      // by then the form's own callback on that stage has queued whatever it asks of the event
      // thread. One pass of the event thread then runs it.
      var settled = new CountDownLatch(1);
      var stopListening = runs.onCompletion(settled::countDown);
      try {
        release.countDown();
        assertTrue(settled.await(5, TimeUnit.SECONDS), "the run finished");
      } finally {
        stopListening.run();
      }
      SwingUtilities.invokeAndWait(() -> {});
      assertEquals(readsBefore, readsStarted(panel), "a closed form starts no read");
      assertEquals(before, historyReads.get(), "a closed form reads no more history");
    } finally {
      release.countDown();
    }
  }

  private static MutationRuns detachedFailureRuns(
      CountDownLatch started, CountDownLatch release, AtomicBoolean cancelled) {
    return MutationTestRuns.create(
        () ->
            new MutationRuns.Command() {
              public ProcessRunner.Result run(Invocation invocation) {
                started.countDown();
                try {
                  release.await();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
                return new ProcessRunner.Nonzero(
                    1,
                    RecoveryPanelTest.stagedRefusal(),
                    "private credential",
                    ProcessLifecycleFixtures.exited());
              }

              public void cancel() {
                cancelled.set(true);
              }
            },
        Duration.ofMinutes(1));
  }

  /// Once the command has started, a failure while presenting it is not a refusal to start, and the
  /// panel must keep showing the run that is changing the world.
  @Test
  void aFailureAfterTheCommandStartsKeepsShowingTheRun(@TempDir Path temporary) throws Exception {
    var fixture = reviewFixture(temporary);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var runs = detachedFailureRuns(started, release, new AtomicBoolean());
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              fixture.site(),
              runs,
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(fixture.exe())),
              MutationReview::capture);
      setReviewInputs(panel[0], fixture.config());
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    var reviewed = new AtomicBoolean();
    while (!reviewed.get() && System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(
          () -> reviewed.set(((JButton) named(panel[0], "mutationEdit")).isEnabled()));
      if (!reviewed.get()) Thread.sleep(10);
    }
    assertTrue(reviewed.get(), "The review did not finish");
    var failOnce = new AtomicBoolean(true);
    SwingUtilities.invokeAndWait(() -> {
      // A screen reader listener that fails when the summary is first renamed stands for any
      // failure while the started run is presented.
      named(panel[0], "mutationSummary")
          .getAccessibleContext()
          .addPropertyChangeListener(e -> {
            if (AccessibleContext.ACCESSIBLE_NAME_PROPERTY.equals(e.getPropertyName())
                && failOnce.getAndSet(false)) throw new IllegalStateException("display failed");
          });
      try {
        ((JButton) named(panel[0], "mutationSubmit")).doClick();
      } catch (IllegalStateException expected) {
        // The display failure reaches the event thread's handler, as any other would.
      }
      var details = ((JTextArea) named(panel[0], "mutationArguments")).getText();
      assertFalse(details.contains("already running"), details);
      assertFalse(failOnce.get(), "The display failure was not raised");
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    awaitHistory(panel[0], 1);
    SwingUtilities.invokeAndWait(() -> {
      var details = ((JTextArea) named(panel[0], "mutationArguments")).getText();
      assertFalse(details.contains("already running"), details);
      assertTrue(details.contains("Running"), details);
      assertSame(
          runs.history(fixture.site()).get(0),
          ((JComboBox<?>) named(panel[0], "mutationHistory")).getSelectedItem());
    });
    release.countDown();
    runs.history(fixture.site()).get(0).completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(panel[0]::close);
  }

  private void submitAndDetach(Path site, Path config, Path exe, MutationRuns runs)
      throws Exception {
    var captured = new CountDownLatch(1);
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          new MutationPanel(
              site,
              runs,
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(exe)),
              (m, e, s, c, n, id) -> {
                try {
                  return MutationReview.capture(m, e, s, c, n, id);
                } finally {
                  captured.countDown();
                }
              });
      ((JTextField) named(panel[0], "mutationConfiguration")).setText(config.toString());
      ((JTextField) named(panel[0], "mutationServer")).setText("sandbox");
      ((JTextField) named(panel[0], "mutationArtifact")).setText("p-49bcd844612d72ac");
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    assertTrue(captured.await(5, TimeUnit.SECONDS));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var ready = new AtomicBoolean();
      SwingUtilities.invokeAndWait(
          () -> ready.set(((JButton) named(panel[0], "mutationEdit")).isEnabled()));
      if (ready.get()) break;
      Thread.sleep(10);
    }
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(((JButton) named(panel[0], "mutationEdit")).isEnabled());
      ((JButton) named(panel[0], "mutationSubmit")).doClick();
      panel[0].close();
    });
  }

  private static long readsStarted(MutationPanel panel) throws Exception {
    var reads = new AtomicLong();
    SwingUtilities.invokeAndWait(() -> reads.set(panel.historyReadsStartedForTest()));
    return reads.get();
  }

  private static MutationPanel openApplyHistory(Path site, Path exe, MutationRuns runs)
      throws Exception {
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() ->
        panel[0] =
            new MutationPanel(
                site,
                runs,
                MutationReview.Mode.APPLY,
                WorkspaceEngine.fixed(new Engine(exe)),
                MutationReview::capture));
    return panel[0];
  }

  /// Commands start folded, so a check of the command text opens its block first.
  private void unfold(Container panel, String toggle) {
    var button = (javax.swing.JToggleButton) named(panel, toggle);
    if (!button.isSelected()) button.doClick();
  }

  private void assertReopenedResult(MutationPanel panel, MutationRuns.Run first) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertSame(first, ((JComboBox<?>) named(panel, "mutationHistory")).getSelectedItem());
      assertFalse(((JTextArea) named(panel, "mutationArguments")).getText().contains("Running."));
      var details = (JTextArea) named(panel, "mutationArguments");
      var text = details.getText();
      assertTrue(text.indexOf("Command:\n") > 0);
      assertTrue(text.indexOf("These process reports") < text.indexOf("Command:\n"));
      assertTrue(text.contains("check and stop it and its child processes before trying again."));
      assertTrue(text.contains("Reported stage 2: record r-000000000001"));
      assertTrue(text.contains("Finding code: AE6007"));
      assertFalse(text.contains("private credential"));
      assertTrue(details.getLineWrap());
      assertEquals(0, details.getCaretPosition());
      unfold(panel, "mutationExact");
      ((JButton) named(panel, "mutationFullCommand")).doClick();
      ((AbstractButton) named(panel, "mutationDetails")).doClick();
      ((AbstractButton) named(panel, "mutationEarlierRuns")).doClick();
      panel.setSize(compact(), 800);
      layoutAll(panel);
      var detailsScroll =
          (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, details);
      assertTrue(detailsScroll.getHeight() >= detailsScroll.getPreferredSize().height);
      panel.setSize(compact(), 640);
      layoutAll(panel);
      assertFalse(named(panel, "mutationInputFields").isVisible());
      var historyComponent = named(panel, "mutationHistory");
      var historyBounds =
          SwingUtilities.convertRectangle(
              historyComponent.getParent(), historyComponent.getBounds(), panel);
      assertTrue(
          historyBounds.y >= 0 && historyBounds.y + historyBounds.height < panel.getHeight());
      assertTrue(historyComponent.isVisible());
      assertTrue(
          detailsScroll.getHeight() >= 8 * details.getFontMetrics(details.getFont()).getHeight());
      assertTrue(((JButton) named(panel, "mutationEdit")).isEnabled());
      assertEquals(
          ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
          detailsScroll.getHorizontalScrollBarPolicy());
      assertTrue(details.getWidth() <= details.getParent().getWidth());
      var close = panel.closeButton();
      var bounds = SwingUtilities.convertRectangle(close.getParent(), close.getBounds(), panel);
      assertTrue(bounds.x >= 0 && bounds.y >= 0);
      assertTrue(bounds.x + bounds.width <= panel.getWidth());
      assertTrue(bounds.y + bounds.height <= panel.getHeight());
    });
    screenshots(panel, "result");
    SwingUtilities.invokeAndWait(panel::close);
  }

  private static void copyMutationFixture(Path source, Path targetRoot) throws Exception {
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = targetRoot.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
  }

  /// With no finished Apply left to undo, the form says why its receipt list is empty, once, beside
  /// the Apply button that is the step before.
  @Test
  void rollBackWithNothingLeftSaysWhy(@TempDir Path temporary) throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path config = temp.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path engine = temp.resolve("ae");
    Files.writeString(engine, "#!/bin/sh\n");
    assertTrue(engine.toFile().setExecutable(true));
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      var p =
          panel[0] =
              new MutationPanel(
                  site,
                  new MutationRuns(),
                  MutationReview.Mode.ROLLBACK,
                  WorkspaceEngine.fixed(new Engine(engine)),
                  MutationReview::capture);
      var requests = new ArrayList<String>();
      p.attachActions(
          new ActionContext() {
            public void run(String action) {
              requests.add(action);
            }

            public String commandLine(String action) {
              return null;
            }

            public void status(String text) {}
          });
      // The site has the plan it applied and rolled back.
      p.refreshDefaults(rollBackChoices(site, config, List.of(), List.of("p-0123456789abcdef")));
      // The dialog's width, so the reason wraps as it does there and is not one long line.
      p.setSize(compact(), 640);
      layoutAll(p);
      var reason = (JTextArea) named(p, "mutationRunReason");
      assertEquals(MutationPanel.NO_RECEIPT, reason.getText());
      assertFalse(named(p, "mutationReview").isEnabled());
      assertEquals(
          MutationPanel.NO_RECEIPT, ((JButton) named(p, "mutationReview")).getToolTipText());
      assertFalse(
          showsText(named(p, "mutationArtifactHint"), MutationPanel.NO_RECEIPT),
          "said once, not under the field as well");
      assertFalse(showsText(p, "Choose an applied change."));
      // The one way on is named for what it does, and it opens Apply.
      var next = (JButton) named(p, "mutationNext");
      assertTrue(next.isVisible());
      assertEquals(MutationPanel.APPLY_A_PLAN, next.getText());
      next.doClick();
      assertEquals(List.of("server.apply"), requests);
    });
    screenshots(panel[0], "rollback-nothing-left");
    SwingUtilities.invokeAndWait(panel[0]::close);
  }

  /// A receipt store Roll back can't use was said under the buttons, away from the empty receipt
  /// field it explains. It is said under that field, once, and Review change still gives it.
  @Test
  void aReceiptStoreProblemIsSaidUnderTheReceiptField(@TempDir Path temporary) throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path config = temp.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path engine = temp.resolve("ae");
    Files.writeString(engine, "#!/bin/sh\n");
    assertTrue(engine.toFile().setExecutable(true));
    var problem =
        "Roll back is unavailable. Receipt r-000000000002 has no request file. A command may"
            + " still be writing it. Wait for it to finish, or choose Inspect saved command"
            + " results if it stopped.";
    SwingUtilities.invokeAndWait(() -> {
      var p =
          new MutationPanel(
              site,
              new MutationRuns(),
              MutationReview.Mode.ROLLBACK,
              WorkspaceEngine.fixed(new Engine(engine)),
              MutationReview::capture);
      p.refreshDefaults(
          new CommandFixture(site)
              .receipts(List.of("r-000000000001"), "r-000000000001")
              .receiptStoreProblem(problem)
              .servers(config, List.of("sandbox"), "sandbox")
              .build());
      p.setSize(compact(), 640);
      layoutAll(p);
      assertTrue(showsText(named(p, "mutationArtifactHint"), problem));
      assertFalse(named(p, "mutationRunReason").isVisible(), "not under the buttons as well");
      assertEquals(1, timesShown(p, problem));
      var review = (JButton) named(p, "mutationReview");
      assertFalse(review.isEnabled());
      assertEquals(problem, review.getToolTipText());
      p.close();
    });
  }

  /// The line beside the buttons names what blocks the review. When that is the receipt field, the
  /// hint under the field would be the same sentence a second time, so the field keeps its outline
  /// and its description and the sentence is said once.
  @Test
  void aProblemWithTheChosenReceiptIsSaidOnce(@TempDir Path temporary) throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path machine = Files.createDirectory(temp.resolve("machine"));
    Path config = machine.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path engine = temp.resolve("ae");
    Files.writeString(engine, "#!/bin/sh\n");
    assertTrue(engine.toFile().setExecutable(true));
    SwingUtilities.invokeAndWait(() -> {
      var p =
          new MutationPanel(
              site,
              new MutationRuns(),
              MutationReview.Mode.ROLLBACK,
              WorkspaceEngine.fixed(new Engine(engine)),
              MutationReview::capture);
      p.refreshDefaults(rollBackChoices(site, config, List.of("r-000000000001")));
      p.setSize(compact(), 640);
      var field = (JTextField) named(p, "mutationArtifact");
      for (var problem :
          Map.of("", "Choose an applied change.", "r-1", "Enter the full ID of an applied change.")
              .entrySet()) {
        field.setText(problem.getKey());
        layoutAll(p);
        assertEquals(problem.getValue(), ((JTextArea) named(p, "mutationRunReason")).getText());
        assertEquals(1, timesShown(p, problem.getValue()), problem.getValue());
        assertEquals(problem.getValue(), field.getAccessibleContext().getAccessibleDescription());
      }
      p.close();
    });
  }

  private static int timesShown(Component root, String words) {
    if (!root.isVisible()) return 0;
    int shown = root instanceof JTextComponent text && text.getText().equals(words) ? 1 : 0;
    if (root instanceof Container container)
      for (var child : container.getComponents()) shown += timesShown(child, words);
    return shown;
  }

  /// A roll back writes a receipt, and the receipt it rolled back can no longer be rolled back. The
  /// form's choices are read again when the site changes, so the finished command's result has to
  /// stay on show although its receipt has left the list.
  @Test
  @Timeout(60)
  void aReportedRollBackWithoutASavedReceiptKeepsItsRecoveryWhenTheSiteChanges(
      @TempDir Path temporary) throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path machine = Files.createDirectory(temp.resolve("machine"));
    Path source = Path.of("src/test/resources/ownership-index/merged-claim");
    copyMutationFixture(source, site);
    Path config = machine.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path engine = machine.resolve("ae");
    Files.writeString(
        engine,
        """
        #!/bin/sh
        printf '%s\n' '{"command":"rollback","event":"started","receipt_id":"r-000000000001","server":"sandbox"}'
        printf '%s\n' '{"cells":0,"event":"finished","path":"receipts/r-000000000003","receipt_id":"r-000000000003","rolls_back":"r-000000000001","left":[{"at":[3,-1,1],"cause":"changed"},{"at":[3,0,1],"cause":"unit"},{"at":[3,1,1],"cause":"changed"}]}'
        """);
    assertTrue(engine.toFile().setExecutable(true));
    String rolledBack = "r-000000000001";
    var ready = new CountDownLatch(1);
    var panel = new MutationPanel[1];
    var handed = new ArrayList<OperationFollowThrough.Operation>();
    var refresh = new ArrayList<Boolean>();
    var runs = new MutationRuns();
    SwingUtilities.invokeAndWait(() -> {
      var p =
          panel[0] =
              new MutationPanel(
                  site,
                  runs,
                  MutationReview.Mode.ROLLBACK,
                  WorkspaceEngine.fixed(new Engine(engine)),
                  MutationReview::capture);
      p.onCompleted((operation, now, settlement) -> {
        handed.add(operation);
        refresh.add(now);
      });
      p.refreshDefaults(
          rollBackChoices(
              site,
              config,
              List.of(rolledBack),
              List.of(),
              new SiteState.Region("overworld", 0, 0, 2, 2)));
      assertEquals(rolledBack, ((JTextField) named(p, "mutationArtifact")).getText());
      ((JCheckBox) named(p, "mutationAcknowledgement"))
          .addPropertyChangeListener(
              "enabled",
              e -> {
                if (Boolean.TRUE.equals(e.getNewValue())) ready.countDown();
              });
      ((JButton) named(p, "mutationReview")).doClick();
    });
    try {
      assertTrue(ready.await(10, TimeUnit.SECONDS));
      submitRollbackWithFollowUp(panel[0]);
      awaitResult(panel[0], "Record: r-3");
      SwingUtilities.invokeAndWait(() -> {});
      assertFalse(Files.exists(site.resolve("receipts/r-000000000003/receipt.json")));
      assertTrue(refresh.isEmpty(), "no automatic refresh without the reported receipt");
      assertTrue(handed.isEmpty(), "a process report alone must not start the follow-up reads");
      assertReportedRollbackSurvivesRefresh(panel[0], site, config);
      assertRecoveredRollback(site, runs);
    } finally {
      SwingUtilities.invokeAndWait(panel[0]::close);
    }
  }

  private void assertRecoveredRollback(Path site, MutationRuns runs) throws Exception {
    var panel =
        SwingTestSignals.onEdt(() -> new RecoveryPanel(site, runs, RecoveryInspection::inspect));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var details = ((JTextArea) named(panel, "recoveryRunDetails")).getText();
        assertTrue(details.contains("You chose to read the world after the command finished."));
        assertFalse(details.contains("Verify last operation"));
        assertTrue(details.contains("The engine reported 0 cells requested for reversal."));
        assertTrue(details.contains("The engine reported 3 cells left in place."));
        assertTrue(
            details.contains(
                "1 cell left because another cell in the same unit was left in place"));
        assertTrue(details.contains("(3, 0, 1)"));
        assertTrue(
            details.indexOf("Saved local results read at") > details.indexOf("3 cells left"));
        assertTrue(details.indexOf("Command:\n") > details.indexOf("Saved local results read at"));
      });
      ReviewScreenshotTest.shootEveryTheme(
          "recovery-rollback-report", panel, panel.getPreferredSize());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private void submitRollbackWithFollowUp(MutationPanel panel) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var p = panel;
      // The reads that follow are on the review the builder confirms, and on by default.
      var follow = (JCheckBox) named(p, "mutationFollowUp");
      assertTrue(follow.isVisible() && follow.isSelected());
      var reads = (JTextComponent) named(p, "mutationFollowCommandPreview");
      assertTrue(reads.getText().contains("fetch snapshot"), reads.getText());
      assertTrue(reads.getText().contains("fetch registry"), reads.getText());
      assertFalse(named(p, "mutationFollowCommandToggle").isVisible());
      // A sandbox asks for no acknowledgement, so the confirming button is ready for the keyboard.
      assertFalse(named(p, "mutationAcknowledgement").isVisible());
      var submit = (JButton) named(p, "mutationSubmit");
      assertTrue(submit.isFocusable());
      assertTrue(submit.isEnabled());
      assertNull(p.defaultButton());
      for (var key : List.of("pressed SPACE", "released SPACE")) {
        var binding = submit.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(key));
        var action = submit.getActionMap().get(binding);
        assertNotNull(action, key);
        action.actionPerformed(new ActionEvent(submit, ActionEvent.ACTION_PERFORMED, key));
      }
    });
  }

  private void assertReportedRollbackSurvivesRefresh(MutationPanel panel, Path site, Path config)
      throws Exception {
    // A refreshed list of choices must leave the reported result on screen.
    SwingUtilities.invokeAndWait(() -> {
      panel.refreshDefaults(rollBackChoices(site, config, List.of()));
      panel.siteFilesWritten(List.of(site.resolve("site.ae")));
      panel.siteFilesMayHaveChanged(null);
      // A later Fetch world changes what the site offers once more.
      panel.refreshDefaults(rollBackChoices(site, config, List.of("r-000000000002")));
    });
    SwingUtilities.invokeAndWait(() -> {
      var p = panel;
      layoutAll(p);
      assertFalse(named(p, "mutationInputFields").isVisible(), "the form stays away");
      var summary = (JTextArea) named(p, "mutationSummary");
      assertTrue(summary.isVisible());
      assertTrue(summary.getText().contains("Record: r-3"), summary.getText());
      assertTrue(summary.getText().contains("The engine reported 0 cells requested for reversal."));
      assertTrue(summary.getText().contains("The engine reported 3 cells left in place."));
      assertTrue(summary.getText().contains("2 cells left because the block changed after Apply."));
      var details = ((JTextArea) named(p, "mutationArguments")).getText();
      assertTrue(details.contains("The engine reported 3 cells left in place."));
      assertTrue(details.contains("(3, -1, 1), (3, 1, 1)"));
      assertTrue(summary.getText().contains("Inspect the records before trying again."));
      assertTrue(showsText(p, "Studio can’t tell if this finished"));
      assertEquals("Studio can’t tell if this finished", p.headingText());
      assertTrue(
          ((JTextArea) named(p, "mutationRunCaption"))
              .getText()
              .startsWith("Roll back change r-1 on sandbox."));
      assertEquals("Close", p.closeButton().getText());
      assertFalse(named(p, "mutationReview").isVisible());
    });
    screenshots(panel, "rollback-finished");
    // Edit inputs is the way back to the form, and it then offers what the site has now.
    SwingUtilities.invokeAndWait(() -> {
      var p = panel;
      ((JButton) named(p, "mutationEdit")).doClick();
      assertTrue(named(p, "mutationInputFields").isVisible());
      assertReplacementRequiresChoice(p);
    });
  }

  private void assertReplacementRequiresChoice(MutationPanel panel) {
    var picker = (JComboBox<?>) named(panel, "mutationArtifactPicker");
    var field = (JTextField) named(panel, "mutationArtifact");
    assertEquals(1, picker.getItemCount());
    assertEquals("r-000000000002", picker.getItemAt(0), "only the remaining receipt is offered");
    assertEquals(-1, picker.getSelectedIndex());
    assertEquals("", field.getText());
    assertFalse(named(panel, "mutationReview").isEnabled());
    picker.setSelectedIndex(0);
    assertEquals("r-000000000002", field.getText());
    assertTrue(named(panel, "mutationReview").isEnabled());
  }

  /// Choices that come while a review is frozen cannot be taken then. When a file change ends the
  /// review, the form that comes back offers them and not the receipt the site no longer has.
  @Test
  @Timeout(60)
  void aReviewEndedByAFileChangeReturnsToTheChoicesTheSiteHasNow(@TempDir Path temporary)
      throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path machine = Files.createDirectory(temp.resolve("machine"));
    Path source = Path.of("src/test/resources/ownership-index/merged-claim");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Path config = machine.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path engine = machine.resolve("ae");
    Files.writeString(engine, "#!/bin/sh\n");
    assertTrue(engine.toFile().setExecutable(true));
    var ready = new CountDownLatch(1);
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      var p =
          panel[0] =
              new MutationPanel(
                  site,
                  new MutationRuns(),
                  MutationReview.Mode.ROLLBACK,
                  WorkspaceEngine.fixed(new Engine(engine)),
                  MutationReview::capture);
      p.refreshDefaults(rollBackChoices(site, config, List.of("r-000000000001")));
      ((JCheckBox) named(p, "mutationAcknowledgement"))
          .addPropertyChangeListener(
              "enabled",
              e -> {
                if (Boolean.TRUE.equals(e.getNewValue())) ready.countDown();
              });
      ((JButton) named(p, "mutationReview")).doClick();
      // These come while the review is being prepared.
      p.refreshDefaults(rollBackChoices(site, config, List.of("r-000000000001")));
    });
    try {
      assertTrue(ready.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        var p = panel[0];
        var field = (JTextField) named(p, "mutationArtifact");
        // These come while the review is frozen, and the review keeps what it froze.
        p.refreshDefaults(rollBackChoices(site, config, List.of("r-000000000002")));
        assertEquals("r-000000000001", field.getText());
        assertTrue(named(p, "mutationAcknowledgement").isEnabled());
        p.siteFilesWritten(List.of(site.resolve("site.ae")));
        assertFalse(named(p, "mutationAcknowledgement").isEnabled(), "the review ended");
        assertTrue(named(p, "mutationInputFields").isVisible());
        assertReplacementRequiresChoice(p);
      });
    } finally {
      SwingUtilities.invokeAndWait(panel[0]::close);
    }
  }

  /// What a person changes while a review is being prepared is newer than the choices the site
  /// offered before, so choices that had to wait for the preparation are not put over it.
  @Test
  @Timeout(60)
  void choicesThatWaitedAreNotPutOverAFieldEditedMeanwhile(@TempDir Path temporary)
      throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    Path machine = Files.createDirectory(temp.resolve("machine"));
    Path source = Path.of("src/test/resources/ownership-index/merged-claim");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Path config = machine.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    Path engine = machine.resolve("ae");
    Files.writeString(engine, "#!/bin/sh\n");
    assertTrue(engine.toFile().setExecutable(true));
    var preparing = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var both = List.of("r-000000000001", "r-000000000002");
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      var p =
          panel[0] =
              new MutationPanel(
                  site,
                  new MutationRuns(),
                  MutationReview.Mode.ROLLBACK,
                  WorkspaceEngine.fixed(new Engine(engine)),
                  (mode, exe, folder, servers, name, id) -> {
                    preparing.countDown();
                    release.await();
                    return MutationReview.capture(mode, exe, folder, servers, name, id);
                  });
      p.refreshDefaults(rollBackChoices(site, config, both));
      ((JButton) named(p, "mutationReview")).doClick();
    });
    try {
      assertTrue(preparing.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        var p = panel[0];
        // The person picks the other receipt while the review is being prepared.
        ((JTextField) named(p, "mutationArtifact")).setText("r-000000000001");
        // Then the site's choices come, and they no longer hold that receipt.
        p.refreshDefaults(rollBackChoices(site, config, List.of("r-000000000002")));
        assertEquals("r-000000000001", ((JTextField) named(p, "mutationArtifact")).getText());
      });
      release.countDown();
      SwingTestSignals.awaitState(
          () -> named(panel[0], "mutationReview").isEnabled(),
          "the form can review again once preparation is over");
      SwingUtilities.invokeAndWait(() -> {
        var p = panel[0];
        assertEquals(
            "r-000000000001",
            ((JTextField) named(p, "mutationArtifact")).getText(),
            "the receipt the person picked stays");
        // The next refresh offers the replacement without preparing a different command.
        p.refreshDefaults(rollBackChoices(site, config, List.of("r-000000000002")));
        assertReplacementRequiresChoice(p);
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(panel[0]::close);
    }
  }

  private static CommandDefaults rollBackChoices(Path site, Path config, List<String> eligible) {
    return rollBackChoices(site, config, eligible, List.of());
  }

  private static CommandDefaults rollBackChoices(
      Path site, Path config, List<String> eligible, List<String> plans) {
    return rollBackChoices(site, config, eligible, plans, null);
  }

  private static CommandDefaults rollBackChoices(
      Path site, Path config, List<String> eligible, List<String> plans, SiteState.Region region) {
    return new CommandFixture(site)
        .plans(plans, "")
        .receipts(List.of("r-000000000001", "r-000000000002"), "r-000000000001")
        .rollback(eligible)
        .servers(config, List.of("sandbox"), "sandbox")
        .regions(region, Map.of())
        .build();
  }

  private void awaitResult(MutationPanel panel, String words) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    var text = new String[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(
          () -> text[0] = ((JTextArea) named(panel, "mutationSummary")).getText());
      if (text[0].contains(words)) return;
      Thread.sleep(20);
    }
    fail("The result did not appear: " + text[0]);
  }

  private static boolean showsText(Component root, String words) {
    if (!root.isVisible()) return false;
    if (root instanceof JLabel label && label.getText() != null && label.getText().contains(words))
      return true;
    if (root instanceof JTextComponent text && text.getText().contains(words)) return true;
    if (root instanceof Container container)
      for (var child : container.getComponents()) if (showsText(child, words)) return true;
    return false;
  }

  private void awaitHistory(MutationPanel panel, int count) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var ready = new AtomicBoolean();
      SwingUtilities.invokeAndWait(() ->
          ready.set(((JComboBox<?>) named(panel, "mutationHistory")).getItemCount() == count));
      if (ready.get()) return;
      Thread.sleep(10);
    }
    fail("History did not load");
  }

  @Test
  @Timeout(120)
  void retainedSelectionSurvivesCompletionThenReportsRealEviction(@TempDir Path temporary)
      throws Exception {
    Path root = temporary.toRealPath();
    Path site = Files.createDirectory(root.resolve("site"));
    Path other = Files.createDirectory(root.resolve("other"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    for (Path targetSite : List.of(site, other)) {
      copyMutationFixture(source, targetSite.resolve(".ae"));
    }
    Path exe = root.resolve("exe"), config = root.resolve("config");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"private\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var paused = pauseSecondApply();
    var runs = paused.runs();
    Function<Path, MutationReview> capture =
        target -> {
          try {
            return MutationReview.capture(
                MutationReview.Mode.APPLY,
                new Engine(exe),
                target,
                config,
                "sandbox",
                "p-49bcd844612d72ac");
          } catch (Exception e) {
            throw new AssertionError(e);
          }
        };
    var first = runs.submit(capture.apply(site));
    first.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    var second = runs.submit(capture.apply(site));
    assertTrue(paused.entered().await(5, TimeUnit.SECONDS));
    Path alias = Files.createSymbolicLink(root.resolve("alias"), site);
    var panel = openApplyHistory(alias, exe, runs);
    awaitHistory(panel, 2);
    var closedPanel = openApplyHistory(alias, exe, runs);
    awaitHistory(closedPanel, 2);
    var closedText = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> {
      closedText.set(((JTextArea) named(closedPanel, "mutationArguments")).getText());
      closedPanel.close();
    });
    assertSelectionSurvivesCompletion(panel, closedPanel, closedText.get(), first, second, paused);
    var otherRun = runs.submit(capture.apply(other));
    otherRun.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    for (int i = 0; i < 99; i++)
      runs.submit(capture.apply(site)).completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    assertEvictedSelectionIsReported(panel, first, otherRun);
  }

  private record PausedApply(
      MutationRuns runs,
      CountDownLatch entered,
      CountDownLatch release,
      CountDownLatch cancellation,
      AtomicInteger started) {}

  private static PausedApply pauseSecondApply() {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var cancellation = new CountDownLatch(1);
    var index = new AtomicInteger();
    var runs =
        MutationTestRuns.create(
            () -> {
              int number = index.incrementAndGet();
              return new MutationRuns.Command() {
                public ProcessRunner.Result run(Invocation invocation) {
                  if (number == 2) {
                    entered.countDown();
                    try {
                      release.await();
                    } catch (InterruptedException e) {
                      Thread.currentThread().interrupt();
                    }
                  }
                  return new ProcessRunner.Nonzero(
                      1, RecoveryPanelTest.stagedRefusal(), "", ProcessLifecycleFixtures.exited());
                }

                public void cancel() {
                  cancellation.countDown();
                }
              };
            },
            Duration.ofMinutes(1),
            (review, result) ->
                new MutationEvidence.Result(
                    HISTORY_SEEN,
                    MutationEvidence.Status.UNKNOWN,
                    "No saved receipt",
                    null,
                    null,
                    List.of(),
                    List.of(),
                    List.of()));
    return new PausedApply(runs, entered, release, cancellation, index);
  }

  private void assertSelectionSurvivesCompletion(
      MutationPanel panel,
      MutationPanel closedPanel,
      String closedText,
      MutationRuns.Run first,
      MutationRuns.Run second,
      PausedApply paused)
      throws Exception {
    var refreshed = new CountDownLatch(1);
    var frozen = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> {
      var history = (JComboBox<?>) named(panel, "mutationHistory");
      history.setSelectedItem(first);
      var details = (JTextArea) named(panel, "mutationArguments");
      frozen.set(details.getText());
      assertFalse(((JButton) named(panel, "mutationCancel")).isEnabled());
      ((JButton) named(panel, "mutationCancel")).doClick();
    });
    assertEquals(1, paused.cancellation().getCount());
    SwingUtilities.invokeAndWait(() -> {
      var history = (JComboBox<?>) named(panel, "mutationHistory");
      history.setSelectedItem(second);
      assertEquals("Run 2 · Apply plan · p-49bcd844612d72ac, Running", historyRowName(history, 1));
      assertTrue(((JButton) named(panel, "mutationCancel")).isEnabled());
      ((JButton) named(panel, "mutationCancel")).doClick();
      assertEquals("Stop apply", ((JButton) named(panel, "mutationCancel")).getText());
      ((JButton) named(panel, "mutationCancel")).doClick();
      history.setSelectedItem(first);
      var details = (JTextArea) named(panel, "mutationArguments");
      frozen.set(details.getText());
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  refreshed.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
    });
    assertTrue(paused.cancellation().await(5, TimeUnit.SECONDS));
    paused.release().countDown();
    second.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    assertTrue(refreshed.await(5, TimeUnit.SECONDS));
    assertEquals(2, paused.started().get());
    SwingUtilities.invokeAndWait(() -> {
      var history = (JComboBox<?>) named(panel, "mutationHistory");
      assertSame(first, history.getSelectedItem());
      assertRepeatedRunsRemainDistinct(history);
      assertEquals(frozen.get(), ((JTextArea) named(panel, "mutationArguments")).getText());
      assertEquals(closedText, ((JTextArea) named(closedPanel, "mutationArguments")).getText());
    });
  }

  private static void assertRepeatedRunsRemainDistinct(JComboBox<?> history) {
    var when = ", Seen " + Dates.dayAndTime(HISTORY_SEEN);
    assertEquals("Run 1 · Apply plan · p-49bcd844612d72ac" + when, historyRowName(history, 0));
    assertEquals("Run 2 · Apply plan · p-49bcd844612d72ac" + when, historyRowName(history, 1));
  }

  @Test
  void historyKeepsTheUncertainOutcomeAfterTheProcessStops(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var engine = fixture.engines.current().orElseThrow();
    var stopped = new CompletableFuture<Void>();
    var runs = uncertainApplyRuns(stopped);
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY, engine, fixture.site, fixture.config, "sandbox", plan.id());
    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    var panel = openApplyHistory(fixture.site, engine.executable(), runs);
    try {
      awaitHistory(panel, 1);
      var picker = SwingTestSignals.onEdt(() -> (JComboBox<?>) named(panel, "mutationHistory"));
      SwingUtilities.invokeAndWait(() -> {
        ((AbstractButton) named(panel, "mutationEarlierRuns")).doClick(0);
        var row = historyRowName(picker, 0);
        assertTrue(row.contains(plan.id()), row);
        assertTrue(row.contains("May still be running"), row);
        assertFalse(row.contains(fixture.root.toString()), row);
      });
      var size = SwingTestSignals.onEdt(panel::getPreferredSize);
      ReviewScreenshotTest.shootEveryTheme("apply-history-uncertain", panel, size);
      stopped.complete(null);
      SwingTestSignals.awaitState(() -> !run.ownershipUnresolved(), "confirmed termination");
      SwingUtilities.invokeAndWait(
          () -> ((JButton) named(panel, "mutationRefreshHistory")).doClick(0));
      awaitResult(panel, "Inspect the saved command results");
      SwingUtilities.invokeAndWait(() -> {
        var row = historyRowName(picker, 0);
        assertTrue(row.contains("Outcome unknown"), row);
        assertFalse(row.contains("May still be running"), row);
      });
    } finally {
      stopped.complete(null);
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static MutationRuns uncertainApplyRuns(CompletableFuture<Void> stopped) {
    var lifecycle =
        new ProcessRunner.Lifecycle(
            ProcessRunner.Launch.LAUNCHED,
            ProcessRunner.DirectTermination.UNKNOWN,
            ProcessRunner.Descendants.OBSERVED_ALIVE_OR_UNKNOWN,
            true,
            Optional.of(stopped));
    return MutationTestRuns.create(
        () ->
            new MutationRuns.Command() {
              public ProcessRunner.Result run(Invocation invocation) {
                return new ProcessRunner.Nonzero(1, "", "", lifecycle);
              }

              public void cancel() {}
            },
        Duration.ofMinutes(1));
  }

  private static String historyRowName(JComboBox<?> history, int index) {
    var popup = (ComboPopup) history.getUI().getAccessibleChild(history, 0);
    var list = popup.getList();
    var renderer = list.getCellRenderer();
    var row =
        renderer.getListCellRendererComponent(list, history.getItemAt(index), index, false, false);
    return row.getAccessibleContext().getAccessibleName();
  }

  private void assertEvictedSelectionIsReported(
      MutationPanel panel, MutationRuns.Run first, MutationRuns.Run otherRun) throws Exception {
    var evicted = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var details = (JTextArea) named(panel, "mutationArguments");
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  if (details.getText().contains("no longer listed")) evicted.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
      ((JButton) named(panel, "mutationRefreshHistory")).doClick();
    });
    assertTrue(evicted.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      var history = (JComboBox<?>) named(panel, "mutationHistory");
      assertNotSame(first, history.getSelectedItem());
      for (int i = 0; i < history.getItemCount(); i++)
        assertNotSame(otherRun, history.getItemAt(i));
      assertTrue(
          ((JTextArea) named(panel, "mutationArguments")).getText().contains("no longer listed"));
      panel.close();
    });
  }

  @Test
  void frozenStageAndRollbackReviewsUseTheActualCommands(@TempDir Path temp) throws Exception {
    var root = temp.toRealPath();
    var config = root.resolve("servers.json");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var engine = root.resolve("ae");
    String plan = "p-e97e74ba688be2ce";
    var release = root.resolve("finish-run");
    Files.writeString(
        engine,
        """
        #!/bin/sh
        printf '%s\n' '{"command":"apply","event":"started","server":"sandbox","plan_id":"PLAN"}'
        if [ "$4" = --dry-run ]; then
          printf '%s\n' '{"event":"finished","plan_id":"PLAN","cells":256}'
        else
          printf '%s\n' '{"cells":100,"event":"stage_finished","path":"receipts/r-000000000002","plan_id":"PLAN","receipt_id":"r-000000000002","stage":1}'
          while [ ! -e "$(dirname "$0")/finish-run" ]; do sleep 0.1; done
          printf '%s\n' '{"event":"finished","plan_id":"PLAN","cells":100}'
        fi
        """
            .replace("PLAN", plan));
    assertTrue(engine.toFile().setExecutable(true));
    for (var scenario : List.of("fetch first", "apply", "roll back")) {
      var mode =
          scenario.equals("roll back") ? MutationReview.Mode.ROLLBACK : MutationReview.Mode.APPLY;
      boolean apply = mode == MutationReview.Mode.APPLY;
      var site =
          Path.of(
                  "src/test/resources",
                  apply ? "contracts/plan-directory/staged" : "ownership-index/merged-claim")
              .toRealPath();
      var id = apply ? plan : "r-000000000001";
      var captured = MutationReview.capture(mode, new Engine(engine), site, config, "sandbox", id);
      assertEquals(
          List.of(
              "--json",
              apply ? "apply" : "rollback",
              id,
              "--servers",
              config.toString(),
              "--server",
              "sandbox"),
          captured.arguments());
      var ready = new CountDownLatch(1);
      var requests = new ArrayList<String>();
      var panel = openCommandReview(site, engine, config, id, mode, ready, requests);
      try {
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        if (scenario.equals("fetch first")) {
          SwingUtilities.invokeAndWait(() -> {
            var fetchFirst = (JButton) named(panel, "mutationFetchFirst");
            assertTrue(fetchFirst.isVisible() && fetchFirst.isEnabled());
            fetchFirst.doClick();
            assertEquals(List.of("server.fetch-world"), requests);
          });
          continue;
        }
        screenshots(panel, apply ? "staged-apply" : "frozen-rollback");
        SwingUtilities.invokeAndWait(() -> assertCommandsAreNamed(panel, apply));
        if (apply) {
          verifyDryRun(panel, captured);
          verifyStagedRun(panel, release);
        }
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }
  }

  /// Each block is headed by what it runs and needs no toggle of its own.
  private void assertCommandsAreNamed(MutationPanel panel, boolean apply) {
    assertFalse(named(panel, "mutationToggle").isVisible());
    var command = commandBlock(panel, "mutationPreview");
    assertTrue(showsText(command, apply ? "Apply command" : "Roll back command"));
    if (apply) {
      assertFalse(named(panel, "mutationDryRunCommandToggle").isVisible());
      assertTrue(showsText(commandBlock(panel, "mutationDryRunCommandPreview"), "Dry run command"));
    }
  }

  private MutationPanel openCommandReview(
      Path site,
      Path engine,
      Path config,
      String id,
      MutationReview.Mode mode,
      CountDownLatch ready,
      List<String> requests)
      throws Exception {
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      var p =
          panel[0] =
              new MutationPanel(
                  site,
                  new MutationRuns(),
                  mode,
                  WorkspaceEngine.fixed(new Engine(engine)),
                  MutationReview::capture);
      p.attachActions(
          new ActionContext() {
            public void run(String action) {
              requests.add(action);
            }

            public String commandLine(String action) {
              return null;
            }

            public void status(String text) {}
          });
      ((JTextField) named(p, "mutationConfiguration")).setText(config.toString());
      ((JTextField) named(p, "mutationServer")).setText("sandbox");
      ((JTextField) named(p, "mutationArtifact")).setText(id);
      var ack = (JCheckBox) named(p, "mutationAcknowledgement");
      ack.addPropertyChangeListener(
          "enabled",
          e -> {
            if (Boolean.TRUE.equals(e.getNewValue())) ready.countDown();
          });
      ((JButton) named(p, "mutationReview")).doClick();
    });
    return panel[0];
  }

  private void verifyDryRun(MutationPanel panel, MutationReview captured) throws Exception {
    var finished = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var p = panel;
      var fetchFirst = (JButton) named(p, "mutationFetchFirst");
      assertTrue(fetchFirst.isVisible() && fetchFirst.isEnabled());
      assertTrue(fetchFirst.getWidth() > 0);
      assertTrue(
          ((JTextArea) named(p, "mutationArguments")).getText().contains("Recorded stages: 3"));
      var realBlock = commandBlock(p, "mutationPreview");
      var dryBlock = commandBlock(p, "mutationDryRunCommandPreview");
      var copied = new ArrayList<String>();
      dryBlock.copier(copied::add);
      realBlock.copier(copied::add);
      dryBlock.copyButton().doClick();
      realBlock.copyButton().doClick();
      assertEquals(
          List.of(
              CommandConfirmation.commands(List.of(captured.dryRunInvocation())),
              CommandConfirmation.commands(List.of(captured.invocation()))),
          copied);
      unfold(p, "mutationExact");
      assertTrue(named(p, "mutationDryRunCommandFullCommand").isVisible());
      assertTrue(named(p, "mutationFullCommand").isVisible());
      var button = (JButton) named(p, "mutationDryRun");
      button.addPropertyChangeListener(
          "enabled",
          e -> {
            if (Boolean.TRUE.equals(e.getNewValue())) finished.countDown();
          });
      button.doClick();
    });
    assertTrue(finished.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          ((JTextArea) named(panel, "mutationDryResult"))
              .getText()
              .contains("The plan has 256 cells. Nothing changed."),
          // The plan's count is never reported as positions checked with the server.
          ((JTextArea) named(panel, "mutationDryResult")).getText());
      assertFalse(
          ((JTextArea) named(panel, "mutationDryResult")).getText().contains("checked 256"));
      // A dry run that succeeded is not described as a problem, in its details' name or
      // in the process line inside them.
      var details = (JTextArea) named(panel, "mutationDryDetailsOutput");
      assertEquals("Command details", details.getAccessibleContext().getAccessibleName());
      assertTrue(details.getText().contains("The command finished."), details.getText());
      assertFalse(details.getText().contains("child processes"), details.getText());
      assertTrue(((JButton) named(panel, "mutationSubmit")).isEnabled());
      assertFalse(named(panel, "mutationAcknowledgement").isVisible());
    });
    screenshots(panel, "dry-run-result");
  }

  private void verifyStagedRun(MutationPanel panel, Path release) throws Exception {
    var staged = new CountDownLatch(1);
    var complete = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var p = panel;
      var stage = (JLabel) named(p, "mutationStageProgress");
      stage.addPropertyChangeListener(
          "text",
          e -> {
            if ("Stage 2 of 3 finished".equals(e.getNewValue())) staged.countDown();
          });
      var stop = (JButton) named(p, "mutationCancel");
      stop.addPropertyChangeListener(
          "enabled",
          e -> {
            if (Boolean.FALSE.equals(e.getNewValue())) complete.countDown();
          });
      ((JButton) named(p, "mutationSubmit")).doClick();
    });
    try {
      assertTrue(staged.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.busyDialog());
        panel.dismiss();
        assertFalse(panel.closeButton().isVisible());
      });
      screenshots(panel, "staged-running");
    } finally {
      Files.createFile(release);
    }
    assertTrue(complete.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() ->
        assertTrue(
            ((JTextArea) named(panel, "mutationSummary"))
                .getText()
                .contains("Finished stages: 2")));
    screenshots(panel, "staged-finished");
  }

  @Test
  void screenshotsInEveryTheme() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var image = new BufferedImage[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel =
            new MutationPanel(
                Path.of("/site"),
                new MutationRuns(),
                MutationReview.Mode.APPLY,
                WorkspaceEngine.fixed(new Engine(Path.of("/stand-in-engine/ae"))),
                MutationReview::capture);
        setReviewInputs(panel, Path.of("/config"));
        assertFalse(((AbstractButton) named(panel, "mutationDetails")).isSelected());
        unfold(panel, "mutationExact");
        ((JButton) named(panel, "mutationFullCommand")).doClick();
        ((AbstractButton) named(panel, "mutationDetails")).doClick();
        image[0] = paint(panel);
        assertEquals(compact(), panel.getWidth());
        var engine = (JTextComponent) named(panel, "mutationEngine");
        assertTrue(engine.getText().contains("/stand-in-engine/ae"));
        assertTrue(engine.getWidth() > 0);
        assertFalse(named(panel, "mutationChooseEngine").isVisible());
        assertNull(panel.defaultButton());
        assertSame(named(panel, "mutationReview"), panel.primaryButton());
        panel.close();
      });
      ImageIO.write(
          image[0],
          "png",
          output
              .resolve(
                  "mutation-panel-engine-"
                      + theme.name().toLowerCase(Locale.ROOT)
                      + "-"
                      + compact()
                      + ".png")
              .toFile());
    }
  }

  @Test
  void applyAndRollBackOfferCancelToTheLeftOfTheActionAndNoDefault() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var mode : List.of(MutationReview.Mode.APPLY, MutationReview.Mode.ROLLBACK)) {
        var panel =
            new MutationPanel(
                Path.of("/site"),
                new MutationRuns(),
                mode,
                WorkspaceEngine.fixed(new Engine(Path.of("/stand-in-engine/ae"))),
                MutationReview::capture);
        try {
          var row = List.of(panel.closeButton().getParent().getComponents());
          assertEquals("Cancel", panel.closeButton().getText());
          assertNull(panel.defaultButton(), mode.name());
          assertSame(named(panel, "mutationReview"), panel.primaryButton(), mode.name());
          assertEquals(row.size() - 1, row.indexOf(panel.primaryButton()));
          assertEquals(row.size() - 2, row.indexOf(panel.closeButton()));
        } finally {
          panel.close();
        }
      }
    });
  }

  /// Whether a component and everything between it and the panel is set to show.
  private static boolean visibleIn(Container panel, Component component) {
    for (var at = component; at != panel; at = at.getParent())
      if (at == null || !at.isVisible()) return false;
    return true;
  }

  private CommandBlock commandBlock(MutationPanel panel, String name) {
    return (CommandBlock) SwingUtilities.getAncestorOfClass(CommandBlock.class, named(panel, name));
  }

  /// Gives the panel its preferred size and paints it.
  private static BufferedImage paint(MutationPanel panel) {
    panel.setSize(panel.getPreferredSize());
    layoutAll(panel);
    panel.setSize(panel.getPreferredSize());
    layoutAll(panel);
    var image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    panel.printAll(graphics);
    graphics.dispose();
    return image;
  }

  private static void screenshots(MutationPanel panel, String state) throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var image = new BufferedImage[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        StudioTheme.refreshTree(panel);
        image[0] = paint(panel);
      });
      ImageIO.write(
          image[0],
          "png",
          output
              .resolve(
                  "mutation-panel-"
                      + state
                      + "-"
                      + theme.name().toLowerCase(Locale.ROOT)
                      + "-"
                      + DialogScaffold.Width.COMPACT.pixels()
                      + ".png")
              .toFile());
    }
  }

  private static void layoutAll(Container parent) {
    parent.doLayout();
    for (Component child : parent.getComponents())
      if (child instanceof Container container) layoutAll(container);
  }
}
