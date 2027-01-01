package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// A module's drawing tool is offered only when the window would start it: the reason the window
/// would refuse it shows on the command, not only as a drawing error after it runs.
@Timeout(60)
class ShapeToolAvailabilityTest {

  private static final Duration WAIT = Duration.ofSeconds(20);

  @TempDir Path temporary;

  @Test
  void theToolSaysWhyTheWindowWouldRefuseItBeforeItRuns() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine));
    var opened = ExtensionUiFixture.openWorld(temporary, Theme.DARK, engine);
    var view = opened.view();
    try {
      var language = opened.site().lsp();
      WorkspaceTestSupport.awaitLoaded(view);
      ExtensionUiFixture.edt(() -> {
        view.editorPanel().open(Path.of("bay/piece.ae"));
        return null;
      });
      EngineWaits.await(
          language,
          () -> language.elements().stream().anyMatch(each -> each.name().equals("bay.sample")),
          WAIT,
          () -> "The engine did not publish sample");
      var element =
          language.elements().stream()
              .filter(each -> each.name().equals("bay.sample"))
              .findFirst()
              .orElseThrow();
      assertTrue(
          WorkspaceStateTestSupport.await(
              view,
              WAIT,
              () ->
                  ExtensionUiFixture.edt(() -> {
                    var editor = view.editorPanel();
                    return Path.of("bay/piece.ae").equals(editor.currentFile())
                        && !editor.isBusy()
                        && !editor.opening();
                  })),
          "the design file opens before the selection");
      var module = ExtensionUiFixture.edt(() -> view.extensionSession().loadedModules().getFirst());
      var action = ModuleContext.actionId(module.name(), "pad");
      var loading =
          ExtensionUiFixture.edt(() -> {
            module
                .context()
                .shapeTool(
                    new Contributions.ShapeTool(
                        "pad",
                        "Pad",
                        "Draw a pad footprint.",
                        "area",
                        Set.of(element.kind()),
                        "no_such_member"));
            view.selectElementForTest(null);
            view.selectElementForTest(element.name());
            assertTrue(view.extensionHost().solveElementLoading(), "the new selection is loading");
            return view.unavailableReason(action);
          });
      // The window can't draw for an element whose members it hasn't read, so the tool isn't
      // offered in the turn that selects it.
      assertNotNull(loading, "the tool is held back while the selection loads");
      assertTrue(
          WorkspaceStateTestSupport.await(
              view,
              WAIT,
              () ->
                  ExtensionUiFixture.edt(() -> {
                    var members = view.elementInspector().currentMembers();
                    return members != null
                        && element.name().equals(members.members().element().name())
                        && !view.extensionHost().solveElementLoading();
                  })),
          "the selected element's members load");
      assertEquals(
          "Select a list of shapes or a shape you haven’t drawn yet.",
          ExtensionUiFixture.edt(() -> view.unavailableReason(action)));
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }
}
