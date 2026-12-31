package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;

/// The run widget's Solve for an earthwork while the pinned Inspector holds another element, on the
/// Earthworks module and engine.
class EarthworksPinnedSolveLiveTest extends EarthworksPadReachSupport {
  @Test
  void theEarthworkTheCaretSelectsIsOfferedWhatItIsOfferedUnpinned() throws Exception {
    var live = open(Theme.DARK, text -> text);
    var view = live.view();
    try {
      var unpinned = offered(live);
      select(live, "bay.berm");
      SwingTestSignals.awaitState(
          () -> "bay.berm".equals(InspectorTestHooks.shownElement(view.elementInspector())),
          "the Inspector to show berm",
          90);
      edt(() -> {
        view.pinInspector(true);
        return null;
      });

      select(live, "bay.grade");

      assertEquals(unpinned, offered(live));
      assertEquals("bay.berm", edt(() -> InspectorTestHooks.shownElement(view.elementInspector())));
    } finally {
      live.close();
    }
  }

  private static void select(Live live, String element) throws Exception {
    edt(() -> {
      live.view().reveal(element);
      return null;
    });
  }

  /// What the Solve button says once the module offers to solve `grade`.
  private static String offered(Live live) throws Exception {
    var solve = live.solve();
    SwingTestSignals.awaitState(
        () ->
            solve.isEnabled()
                && "Solve bay.grade".equals(solve.getText())
                && SOLVE.equals(solve.getClientProperty("studio.actionId")),
        "Solve grade to be offered",
        90);
    return edt(() -> solve.getAccessibleContext().getAccessibleName());
  }
}
