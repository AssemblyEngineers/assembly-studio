package org.assemblyengine.studio.workspace.drawing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.junit.jupiter.api.Test;

/// Why a host shape edit is refused names the first thing the builder has to fix.
class ShapeEditReasonTest {
  private static final WorkspaceClient.ElementTarget PIECE =
      new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));

  private LanguageServer.State state = LanguageServer.State.READY;
  private boolean checking;
  private Optional<String> snapshot = Optional.empty();

  @Test
  void refusalsComeInTheOrderTheBuilderMustFixThem() throws Exception {
    var channel =
        new RecordedServe(
            Path.of(System.getProperty("studio.root", ".."))
                .resolve("fixtures/test-extension/recordings"));
    var members = new WorkspaceClient(channel).members(PIECE.path(), PIECE.start()).join();
    String name = members.element().name();
    var library = new WorkspaceClient.ElementTarget(".ae/libraries/piece.ae", PIECE.start());
    SwingUtilities.invokeAndWait(() -> {
      try (var ui = new ToolPanelHarness(Theme.DARK, language(), channel, path -> "original")) {
        var panel = ui.panel;
        assertEquals(ToolBlocker.SELECT_ELEMENT.text(), panel.shapeEditReason());
        state = LanguageServer.State.STOPPED;
        assertEquals(EngineReadiness.NOT_RUNNING, panel.shapeEditReason());
        state = LanguageServer.State.READY;

        panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
        assertNull(panel.shapeEditReason());
        snapshot = Optional.of("a later check");
        assertEquals("Wait for the selected element to finish loading.", panel.shapeEditReason());

        panel.select(InspectorTestHooks.memberSelection(library, members, true));
        assertEquals(name + " is in a locked library.", panel.shapeEditReason());
        panel.select(InspectorTestHooks.memberSelection(PIECE, members, true));
        checking = true;
        assertEquals("piece.ae changed. Wait for the preview to update.", panel.shapeEditReason());
        checking = false;
        assertEquals(
            "Fix the findings in the design before editing this shape.", panel.shapeEditReason());

        panel.externalJobs(() -> true, () -> "Solving piece", () -> {});
        assertEquals("Solving piece…", panel.shapeEditReason());
      }
    });
  }

  private LanguageServer language() {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> state;
                  case "checkingDesign" -> checking;
                  case "elementsSnapshot" -> snapshot;
                  case "connectionGeneration" -> 1L;
                  case "onChange" -> (Runnable) () -> {};
                  default -> method.invoke(fallback, args);
                });
  }
}
