package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.agent.AgentPanel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// No design file is created while an agent may be writing the site or its changes are in Review,
/// since the file would be counted as the agent's change.
class NewDesignFileGuardTest {
  private static final String ID = "file.new-design";
  private static final String AGENT = "Wait for the agent to finish before creating a design file.";
  private static final String REVIEW = "Finish the open review before creating a design file.";
  private static final Path CHANGES =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/changes/neotrains-east");
  private static final String BEFORE_CELLS = ".ae/scene/cells/" + "aa".repeat(32) + ".json";
  private static final String AFTER_CELLS = ".ae/scene/cells/" + "bb".repeat(32) + ".json";

  @TempDir Path temp;
  private Path site;
  private WorkspaceView view;
  private final StandIns standIns = new StandIns();
  private final AtomicReference<String> cellsPath = new AtomicReference<>(BEFORE_CELLS);
  private final List<Path> created = new ArrayList<>();
  private final List<DialogScaffold> dialogs = new ArrayList<>();

  @BeforeEach
  void open() throws Exception {
    site = Files.createDirectories(temp.resolve("gate")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site gate {\n  language = 1\n}\n");
    Files.writeString(site.resolve("gate.ae"), "block deck {\n  box = [0, 0, 0]\n}\n");
    Files.createDirectories(site.resolve(".ae/scene/cells"));
    Files.copy(CHANGES.resolve("before.json"), site.resolve(BEFORE_CELLS));
    Files.copy(CHANGES.resolve("after.json"), site.resolve(AFTER_CELLS));
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    // A declined site is never asked and starts no engine.
    preferences.setSiteTrust(site, false);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var mutations = new MutationRuns();
      view =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .mutationRuns(mutations)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
      proposals(view.proposals()).cellsForTest(cellsPath::get);
      proposals(view.proposals()).noticeForTest(text -> {});
      // The dialog is kept open, as a builder leaves it open, so a later Create can be pressed.
      standIns.newDesignFile.set((suggested, blocked, io, done) -> {
        var dialog =
            NewDesignFileDialog.createScaffold(
                site,
                suggested,
                blocked,
                NewDesignFileDialogTest.INLINE,
                file -> {
                  created.add(file);
                  done.accept(file);
                },
                file -> {});
        field(dialog).setText("platform");
        dialogs.add(dialog);
      });
    });
    WorkspaceTestSupport.awaitLoaded(view);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (ui(() -> proposals(view.proposals()).proposal()) == null) {
      assertTrue(System.nanoTime() < deadline, "the review store never opened");
      Thread.sleep(5);
    }
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void theCheckpointAnAgentReservesBlocksTheCommandAndAnOpenDialog() throws Exception {
    run(ID);
    assertEquals(1, dialogs.size(), "the dialog opens while nothing is in the way");

    // The turn's checkpoint is reserved before the Agent pane reports a running turn.
    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    assertTrue(ui(() -> view.proposals().agentOwnsDisk()));
    assertFalse(ui(() -> find(view, AgentPanel.class).turnRunning()));
    assertEquals(AGENT, ui(() -> view.unavailableReason(ID)));
    // A new kit is a file of the site too, and is named for what it is.
    assertEquals(
        "Wait for the agent to finish before creating a kit.",
        ui(() -> view.unavailableReason("kit.new")));
    run(ID);
    assertEquals(1, dialogs.size(), "no second dialog opens");
    assertEquals(AGENT, ui(() -> view.statusBar().message()));
    assertEquals(
        "Wait for the agent to finish before renaming an element.", renameUnavailableReason());

    // Create in the dialog that was already open asks again.
    SwingUtilities.invokeAndWait(() -> dialogs.getFirst().primaryButton().doClick());
    assertFalse(ui(() -> dialogs.getFirst().dismissed()));
    assertEquals(AGENT, ui(() -> problem(dialogs.getFirst())));
    assertTrue(created.isEmpty());
    assertEquals(List.of("gate.ae", "site.ae"), designFilesOnDisk());

    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    assertFalse(ui(() -> view.proposals().isOpen()), "a turn that changed nothing opens no review");
    assertNull(ui(() -> view.unavailableReason(ID)));
    assertEquals("Wait for the engine to check the selected element.", renameUnavailableReason());
    SwingUtilities.invokeAndWait(() -> dialogs.getFirst().primaryButton().doClick());
    assertEquals(List.of(Path.of("platform.ae")), created);
    assertEquals(List.of("gate.ae", "platform.ae", "site.ae"), designFilesOnDisk());
  }

  @Test
  void anOpenReviewBlocksTheCommandAndAnOpenDialog() throws Exception {
    run(ID);
    assertEquals(1, dialogs.size());

    var turn = ui(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    Files.writeString(site.resolve("gate.ae"), "the agent changed the design\n");
    cellsPath.set(AFTER_CELLS);
    ui(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertFalse(ui(() -> view.proposals().agentOwnsDisk()), "the agent has finished writing");

    assertEquals(REVIEW, ui(() -> view.unavailableReason(ID)));
    // The editor may still be taking up the agent's file, which it says first.
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!"Finish the open review before renaming an element.".equals(renameUnavailableReason())
        && System.nanoTime() < deadline) Thread.sleep(20);
    assertEquals("Finish the open review before renaming an element.", renameUnavailableReason());
    assertEquals(
        "Finish the open review before editing shapes.",
        ui(() -> view.unavailableReason("scene.retry-edit")));
    run(ID);
    assertEquals(1, dialogs.size(), "no second dialog opens");
    assertEquals(REVIEW, ui(() -> view.statusBar().message()));
    SwingUtilities.invokeAndWait(() -> dialogs.getFirst().primaryButton().doClick());
    assertFalse(ui(() -> dialogs.getFirst().dismissed()));
    assertEquals(REVIEW, ui(() -> problem(dialogs.getFirst())));
    assertTrue(created.isEmpty());
    assertEquals(List.of("gate.ae", "site.ae"), designFilesOnDisk());
  }

  private List<String> designFilesOnDisk() throws IOException {
    try (var files = Files.list(site)) {
      return files
          .filter(Files::isRegularFile)
          .map(file -> file.getFileName().toString())
          .sorted()
          .toList();
    }
  }

  private void run(String id) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run(id));
  }

  private String renameUnavailableReason() throws Exception {
    return ui(() -> {
      view.selectElementForTest("gate");
      return view.unavailableReason("edit.rename-element");
    });
  }

  private <T> T ui(java.util.function.Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }

  private static <T> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (Component child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }

  /// Why the dialog refused, said under its buttons.
  private static String problem(Container dialog) {
    for (Component child : dialog.getComponents()) {
      if (child instanceof Prose said && NewDesignFileDialog.PROBLEM.equals(said.getName()))
        return said.getText();
      if (child instanceof Container nested) {
        var found = problem(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JTextField field(Container root) {
    for (Component child : root.getComponents()) {
      if (child instanceof JTextField field && NewDesignFileDialog.FIELD.equals(field.getName()))
        return field;
      if (child instanceof Container nested) {
        var found = field(nested);
        if (found != null) return found;
      }
    }
    return null;
  }
}
