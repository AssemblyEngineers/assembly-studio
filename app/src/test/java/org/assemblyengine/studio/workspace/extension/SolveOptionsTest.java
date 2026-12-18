package org.assemblyengine.studio.workspace.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.actions.StudioAction;
import org.junit.jupiter.api.Test;

/// A choice from Solve options runs only while the solve that offered it is still on offer.
class SolveOptionsTest {
  private static final String UNDO = "extension.example.action.undo";

  @Test
  void aChoiceFromAMenuWhoseOptionsWereReplacedRunsNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var menu = new Fixture();
      menu.options.show();
      menu.replace();
      assertFalse(menu.current.getAsBoolean(), "the open menu closes with its options");
      menu.choose.accept(menu.action);
      assertEquals(0, menu.runs);
      assertEquals(0, menu.started, "a stale choice does not count as a command");
    });
  }

  @Test
  void aChoiceWhoseOptionsTheCommandStartReplacedRunsNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var menu = new Fixture();
      menu.onStart = menu::replace;
      menu.options.show();
      menu.choose.accept(menu.action);
      assertEquals(1, menu.started);
      assertEquals(0, menu.runs);
      assertEquals(0, menu.asked, "the extension is not asked about a stale choice");
    });
  }

  @Test
  void aChoiceWhoseOptionsTheExtensionReplacedWhileAskedRunsNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var menu = new Fixture();
      menu.onAsk = menu::replace;
      menu.options.show();
      menu.choose.accept(menu.action);
      assertEquals(1, menu.asked);
      assertEquals(0, menu.runs);
    });
  }

  @Test
  void aCurrentChoiceRunsOnceAndAStudioCommandGoesTheMenusWay() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var menu = new Fixture();
      menu.options.show();
      assertTrue(menu.current.getAsBoolean());
      menu.choose.accept(menu.action);
      assertEquals(1, menu.runs);
      assertEquals(1, menu.started);

      var undo = Actions.get("edit.undo-workspace-edit");
      menu.offered = new ElementSolveWorkflow.Options(null, 1, List.of(undo));
      menu.options.show();
      menu.choose.accept(undo);
      assertEquals(List.of(undo.id()), menu.studioCommands);
      assertEquals(1, menu.started, "the menus count Studio's own commands themselves");
    });
  }

  @Test
  void theMenuSaysWhyItCannotOpen() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var menu = new Fixture();
      menu.ready = false;
      assertEquals("This workspace is still opening.", menu.options.unavailableReason());
      menu.ready = true;
      assertNull(menu.options.unavailableReason());
      menu.offered = null;
      assertEquals("No options.", menu.options.unavailableReason());
    });
  }

  /// One solve's options over a menu that records what it was given.
  private static final class Fixture implements SolveOptions.Menu {
    private final SiteActions actions = new SiteActions();
    private final StudioAction action;
    private final List<String> studioCommands = new ArrayList<>();
    private final SolveOptions options;
    private ElementSolveWorkflow.Options offered;
    private boolean ready = true;
    private BooleanSupplier current;
    private Consumer<StudioAction> choose;
    private Runnable onStart = () -> {};
    private Runnable onAsk = () -> {};
    private int runs;
    private int started;
    private int asked;

    Fixture() {
      actions.register(
          SiteAction.of(UNDO, "Undo solve", () -> runs++)
              .availableWhen(() -> {
                asked++;
                onAsk.run();
                return null;
              }));
      action = actions.find(UNDO).orElseThrow();
      offered = new ElementSolveWorkflow.Options(null, 1, List.of(action));
      options =
          new SolveOptions(
              () -> offered,
              () -> "No options.",
              this,
              actions,
              studioCommands::add,
              () -> {
                started++;
                onStart.run();
              });
    }

    /// The workflow offers a new set, which looks the same as the one before.
    void replace() {
      offered = new ElementSolveWorkflow.Options(null, 1, List.of(action));
    }

    @Override
    public boolean ready() {
      return ready;
    }

    @Override
    public void show(
        List<StudioAction> actions, BooleanSupplier current, Consumer<StudioAction> choose) {
      this.current = current;
      this.choose = choose;
    }
  }
}
