package org.assemblyengine.studio.workspace.drawing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// The reasons a drawing tool cannot use the selection, in the order the builder fixes them.
class DrawingSelectionTest {
  private static final WorkspaceClient.ElementTarget PIECE =
      new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));
  private static final WorkspaceClient.ElementTarget LIBRARY =
      new WorkspaceClient.ElementTarget(".ae/libraries/piece.ae", PIECE.start());
  private static WorkspaceClient.Members members;

  private LanguageServer.State state = LanguageServer.State.READY;
  private boolean checking;
  private Optional<String> snapshot = Optional.empty();
  private final DrawingSelection selection = new DrawingSelection(language());

  @BeforeAll
  static void readMembers() {
    var channel =
        new RecordedServe(
            Path.of(System.getProperty("studio.root", ".."))
                .resolve("fixtures/test-extension/recordings"));
    members = new WorkspaceClient(channel).members(PIECE.path(), PIECE.start()).join();
  }

  @Test
  void aToolsReasonsComeInTheOrderTheBuilderMustFixThem() {
    String name = members.element().name();
    var kinds = List.of(members.element().kind());
    state = LanguageServer.State.STOPPED;
    assertEquals(EngineReadiness.NOT_RUNNING, selection.reason(kinds));
    state = LanguageServer.State.READY;
    assertEquals(ToolBlocker.SELECT_ELEMENT.text(), selection.reason(kinds));

    assertTrue(selection.update(selected(LIBRARY, members, true)));
    snapshot = Optional.of("a later check");
    assertEquals("Wait for the selected element to finish loading.", selection.reason(kinds));
    snapshot = Optional.empty();
    assertEquals(name + " is in a locked library.", selection.reason(kinds));

    selection.update(selected(PIECE, members, true));
    assertEquals(
        "Fix the findings in the design before editing this element.", selection.reason(kinds));
    checking = true;
    assertEquals(
        "piece.ae changed. Wait for the preview to update.", selection.readOnlyReason("element"));
    checking = false;

    selection.update(selected(PIECE, members, false));
    assertNull(selection.reason(kinds));
    assertEquals(
        "Select an element this tool can edit: nothing.", selection.reason(List.of("nothing")));
  }

  @Test
  void theSameSelectionIsNoLongerTheSameOnceItsSnapshotChanges() {
    var original = selected(PIECE, members, false);
    String name = members.element().name();
    selection.update(original);
    assertFalse(selection.update(original), "an unchanged report is not an update");
    assertTrue(selection.same(original, name));
    assertFalse(selection.same(original, "another"));

    var retained = members.retained();
    var later =
        new WorkspaceClient.Members(
            new Retained(
                retained.compile() + 1, retained.snapshot() + "-later", retained.versions(), false),
            members.element(),
            members.members(),
            members.solved(),
            members.presentation(),
            members.groups());
    selection.update(selected(PIECE, later, false));
    assertFalse(selection.same(original, name));
  }

  private static ElementInspector.MemberSelection selected(
      WorkspaceClient.ElementTarget target, WorkspaceClient.Members read, boolean readOnly) {
    return InspectorTestHooks.memberSelection(target, read, readOnly);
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
                  default -> method.invoke(fallback, args);
                });
  }
}
