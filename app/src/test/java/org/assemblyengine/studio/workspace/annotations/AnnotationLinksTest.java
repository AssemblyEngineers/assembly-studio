package org.assemblyengine.studio.workspace.annotations;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.MemberSelection;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;

/// A new note is placed on the selected element, with the part the Inspector shows only when the
/// Inspector's reply is for that element in that file.
class AnnotationLinksTest {
  private static final Element DECK =
      new Element("deck", "cells", "kernel", "decks.ae", 0, 3, null);
  private static final ElementShapes.ShapeId RISE = new ElementShapes.ShapeId("rise", -1, null);

  private final ElementSelection selection = new ElementSelection();
  private final AtomicBoolean current = new AtomicBoolean(true);
  private final AtomicReference<MemberSelection> members = new AtomicReference<>();
  private final AtomicReference<ElementShapes.ShapeId> address = new AtomicReference<>();
  private final AnnotationLinks links =
      new AnnotationLinks(selection, language(), members::get, address::get);

  @Test
  void nothingSelectedPlacesNothing() {
    assertEquals(Optional.empty(), links.target());
  }

  @Test
  void theFileComesFromTheSelectionOrTheDesign() {
    onEdt(() -> selection.select("deck", Path.of("decks.ae")));
    assertEquals(target(Optional.empty()), links.target().orElseThrow());
    onEdt(() -> selection.select(null));
    onEdt(() -> selection.select("deck"));
    assertEquals(target(Optional.empty()), links.target().orElseThrow());
  }

  @Test
  void theKindIsKeptOnlyWhileTheDesignIsCurrent() {
    current.set(false);
    onEdt(() -> selection.select("deck", Path.of("decks.ae")));
    assertEquals(
        new Annotations.Target("deck", Optional.of("decks.ae"), Optional.empty(), Optional.empty()),
        links.target().orElseThrow());
  }

  @Test
  void theInspectorsPartIsAddedForTheSameElementInTheSameFile() {
    onEdt(() -> selection.select("deck", Path.of("decks.ae")));
    members.set(reply("deck", "decks.ae"));
    address.set(RISE);
    assertEquals(
        target(Optional.of(new Annotation.MemberAddress(RISE, "Rise"))),
        links.target().orElseThrow());

    members.set(reply("deck", "other.ae"));
    assertEquals(target(Optional.empty()), links.target().orElseThrow());
    members.set(reply("bridge", "decks.ae"));
    assertEquals(target(Optional.empty()), links.target().orElseThrow());
  }

  /// The selection changes on the event thread, as the window changes it.
  private static void onEdt(Runnable step) {
    try {
      SwingUtilities.invokeAndWait(step);
    } catch (Exception failure) {
      throw new AssertionError(failure);
    }
  }

  private static Annotations.Target target(Optional<Annotation.MemberAddress> part) {
    return new Annotations.Target("deck", Optional.of("decks.ae"), part, Optional.of("cells"));
  }

  private static MemberSelection reply(String element, String file) {
    var rise = new Member("rise", MemberType.INTEGER, true, List.of(), List.of(), Optional.empty());
    var identity = new WorkspaceClient.ElementRef(element, "cells", "kernel");
    var members =
        new WorkspaceClient.Members(
            new Retained(1, "snapshot", Map.of(file, 1), false),
            identity,
            List.of(rise),
            Map.of(),
            Map.of(),
            List.of());
    return InspectorTestHooks.memberSelection(
        new WorkspaceClient.ElementTarget(file, new Position(0, 0)), members, false);
  }

  private LanguageServer language() {
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "designCurrent" -> current.get();
                  case "elements" -> List.of(DECK);
                  default -> method.invoke(unavailable, args);
                });
  }
}
