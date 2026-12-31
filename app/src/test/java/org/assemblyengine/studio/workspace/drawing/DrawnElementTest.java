package org.assemblyengine.studio.workspace.drawing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.Test;

/// Without a language-server binding, as in demo and recorded sessions, a drawing finds its
/// element's block in the source text.
class DrawnElementTest {
  private boolean checking;
  private List<LanguageServer.Element> elements = List.of();
  private String source =
      """
      site demo {
      }

        earthwork earthwork_2 {
          depth: 2
        }
      """;

  @Test
  void anUnboundDrawingFindsItsBlockAndFallsBackToTheEndOfTheFile() {
    var drawn = new DrawnElement(language(), path -> source, null, ignored -> {});
    var original = Target.of("piece.ae", new WorkspaceEdit.Position(9, 9));
    assertEquals(original.start(), drawn.target(original).start(), "no element yet");

    drawn.scratch("earthwork", "piece.ae", "earthwork_2");
    var found = drawn.target(original);
    assertEquals("piece.ae", found.path());
    assertEquals(new WorkspaceEdit.Position(3, 2), found.start());

    source = "site demo {\n}\n";
    assertEquals(new WorkspaceEdit.Position(2, 0), drawn.target(original).start());

    checking = true;
    assertNull(drawn.target(original), "a design check may still bind the element");
  }

  @Test
  void aNewElementNameSkipsNamesTheSourceAlreadyUses() {
    var drawn = new DrawnElement(language(), path -> source, null, ignored -> {});
    assertEquals("earthwork_1", drawn.uniqueName("earthwork", "earthwork_3"));
    assertEquals("earthwork_3", drawn.uniqueName("earthwork", "earthwork_1 earthwork_2"));
    assertEquals("water_1", drawn.uniqueName("water_body", ""));
  }

  @Test
  void aWorldDrawingReservesNamesAlreadyUsedInOtherDesignFiles() {
    elements =
        List.of(
            new LanguageServer.Element(
                "bay.earthwork_1", "earthwork", "fixture", "bay/other.ae", 0, 1, null));
    var drawn = new DrawnElement(language(), path -> source, null, ignored -> {});
    drawn.useAssembly("bay");
    assertEquals("earthwork_3", drawn.uniqueName("earthwork", source));
  }

  @Test
  void aWorldDrawingSelectsTheQualifiedElementAtItsLocalDeclaration() {
    var selected = new ArrayList<String>();
    var drawn = new DrawnElement(language(), path -> source, null, ignored -> {});
    drawn.useAssembly("bay");
    drawn.onSelectElement((element, position) -> {
      selected.add(element.id());
      assertEquals(new WorkspaceEdit.Position(3, 2), position);
    });
    drawn.scratch("earthwork", "bay/piece.ae", "earthwork_2");
    var after =
        drawn.after(List.of(new Point(1, 2, 3), new Point(4, 5, 6)), source, new ToolClient.Box());
    assertEquals(List.of("bay.earthwork_2"), selected);
    assertEquals("bay.earthwork_2", after.elements().getFirst().id());
  }

  @Test
  void aFinishedDrawingReportsAndSelectsTheElementItAdded() {
    var reports = new ArrayList<String>();
    var selected = new ArrayList<WorkspaceEdit.Position>();
    var drawn = new DrawnElement(language(), path -> source, null, reports::add);
    drawn.onSelectElement((element, position) -> selected.add(position));
    drawn.scratch("earthwork", "piece.ae", "earthwork_2");
    var after = drawn.after(List.of(), source, null);
    assertEquals(List.of("earthwork_2 added."), reports);
    assertEquals(List.of(new WorkspaceEdit.Position(3, 2)), selected);
    assertEquals("earthwork_2", after.elements().getFirst().id());
  }

  /// A box tool finished by its pick reports the element with no corners to report.
  @Test
  void anElementFinishedWithoutItsBoxIsReportedAsUpdated() {
    var reports = new ArrayList<String>();
    var drawn = new DrawnElement(language(), path -> source, null, reports::add);
    var members =
        new WorkspaceClient.Members(
            new Retained(1, "a".repeat(64), Map.of(), false),
            new WorkspaceClient.ElementRef("earthwork_2", "earthwork", "fixture"),
            List.of(),
            Map.of(),
            Map.of(),
            List.of());
    drawn.bind(members, "piece.ae");
    drawn.after(List.of(), source, new ToolClient.Box());
    assertEquals(List.of("earthwork_2 updated."), reports);
  }

  private LanguageServer language() {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "retainedTarget" -> Optional.empty();
                  case "checkingDesign" -> checking;
                  case "elementsSnapshot" -> Optional.empty();
                  case "elements" -> elements;
                  default -> throw new UnsupportedOperationException(method.getName());
                });
  }
}
