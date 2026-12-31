package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SolvePreviewSteps.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.event.KeyEvent;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.extension.ElementSolveWorkflow;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The commands that solve one element: what they tell the module's solve about the keys typed
/// since the builder asked, and what they do while another solve waits.
class SolveCommandsTest {
  private static final String ELEMENT = "grade";
  private static final String SOLVE = "extension.example.action.solve";
  private static final Path DESIGN = Path.of("grade.ae");

  private final ElementSelection selection = new ElementSelection();
  private final SiteActions actions = new SiteActions();
  private final StatusBar[] status = new StatusBar[1];
  private final CommandBindings bindings = new CommandBindings();
  // What the module's solve would be told: whether a key was pressed since it was asked for.
  private final List<Boolean> typed = new ArrayList<>();
  private boolean checking;
  private SolvePreview preview;
  private ElementSolveWorkflow solves;
  private SolveCommands commands;

  @BeforeEach
  void open() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var language = language();
      status[0] = new StatusBar();
      preview = new SolvePreview(new JPanel(), () -> false, listener -> () -> {}, () -> {});
      solves =
          new ElementSolveWorkflow(
              language,
              new PendingSolves(language),
              selection,
              actions,
              () -> module(language),
              () -> false);
      var availability =
          new SolveAvailability(
              language,
              solves,
              selection,
              null,
              () -> null,
              () -> ExtensionWorkspace.SolveEngine.READY,
              () -> null,
              () -> false);
      commands =
          new SolveCommands(
              null,
              solves,
              availability,
              () -> null,
              null,
              null,
              status[0],
              new SolveCommands.Updates() {
                @Override
                public void choosing() {}

                @Override
                public void chosen() {}

                @Override
                public void cancelled() {}
              },
              preview,
              null,
              () -> null);
      commands.bind(bindings);
      actions.register(SiteAction.of(SOLVE, "Solve grade", this::startAsTheHostDoes));
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      preview.dispose();
      solves.close();
    });
  }

  // Plant: the keys are noted only when the module's solve starts, so those typed while the
  // selection was read are lost and the card takes the keyboard from the builder.
  @ParameterizedTest
  @ValueSource(strings = {"solve.last-element", "solve.for-plan"})
  void keysTypedWhileTheTargetIsReadAreToldToTheModulesSolve(String command) throws Exception {
    for (boolean typing : new boolean[] {false, true}) {
      SwingUtilities.invokeAndWait(() -> {
        remember();
        checking = true;
        ask(command);
        assertEquals(ELEMENT, selection.current());
        if (typing) send(new JPanel(), KeyEvent.KEY_PRESSED, KeyEvent.VK_A);
        checking = false;
        solves.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {});
    }
    assertEquals(List.of(false, true), typed);
  }

  // Plant: a second solve moves the selection under the waiting card, or passes without a word.
  @Test
  void aSolveAskedForWhileAnotherWaitsSaysSoAndSelectsNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      preview.ask(
          () -> SolveContent.element(language(), ELEMENT, "ae solve", null), () -> {}, () -> {});
      commands.solveForPlan(List.of(ELEMENT));
      assertEquals(SolveCommands.WAITING, status[0].message());
      assertNull(selection.current());
    });
  }

  private void ask(String command) {
    if (command.equals("solve.for-plan")) commands.solveForPlan(List.of(ELEMENT));
    else assertNull(bindings.dispatch(command, null, null));
  }

  /// Leaves a last solve for Solve with nothing selected to run again.
  private void remember() {
    checking = false;
    selection.select(ELEMENT, DESIGN);
    solves.refresh();
    selection.select(null);
    solves.refresh();
  }

  private void startAsTheHostDoes() {
    typed.add(preview.typing().getAsBoolean());
  }

  private ElementSolveWorkflow.Solver module(LanguageServer language) {
    return new ElementSolveWorkflow.Solver() {
      @Override
      public ElementSolveWorkflow.Report selectedSolve() {
        if (!ELEMENT.equals(selection.current())) return null;
        var target = ElementSolveWorkflow.Target.find(language, ELEMENT, DESIGN);
        var standing =
            new SolveStatus(
                ELEMENT,
                SolveStanding.NEEDS_SOLVE,
                Optional.of(SOLVE),
                Optional.empty(),
                Optional.empty());
        return new ElementSolveWorkflow.Report(standing, target, SOLVE, null);
      }

      @Override
      public String recallUnavailableReason(ElementSolveWorkflow.Target target) {
        return null;
      }

      @Override
      public boolean selectedElementRead() {
        return true;
      }
    };
  }

  private LanguageServer language() {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "connectionGeneration", "designSourceRevision" -> 1L;
                  case "elementsRevision", "designCheckRevision" -> 1L;
                  case "checkingDesign" -> checking;
                  case "designCurrent" -> !checking;
                  case "checkedWithChosenInputs" -> true;
                  case "pendingSolveCount" -> java.util.OptionalInt.empty();
                  case "diagnostics" ->
                      List.of(
                          new LanguageServer.Diagnostic(
                              DESIGN.toString(),
                              0,
                              0,
                              1,
                              1,
                              "AE3005",
                              "Needs solve",
                              "absent",
                              "Needs solve",
                              FindingCells.none(),
                              "",
                              "",
                              ELEMENT,
                              true));
                  case "elementsSnapshot" -> Optional.of("binding");
                  case "retainedTarget" ->
                      checking
                          ? Optional.empty()
                          : Optional.of(
                              new LanguageServer.ElementKey(DESIGN.toString(), 0, 0, "binding"));
                  case "elements" ->
                      List.of(
                          new LanguageServer.Element(
                              ELEMENT, "earthwork", "example", DESIGN.toString(), 0, 4, null));
                  default -> throw new AssertionError(method);
                });
  }
}
