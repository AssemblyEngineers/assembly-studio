package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.junit.jupiter.api.Test;

class SchematicSnapshotTest {
  @Test
  void exactBudgetsAndEmptyEntriesAreCountedWithoutPartialResults() {
    var calls = new AtomicInteger();
    var run = new Run(0, 0, 0, 1, "write", "stone");
    var lsp = server(calls, List.of(run, run));
    var elements = new ArrayList<>(List.of(element("a"), element("b")));
    var complete = SchematicSnapshot.collect(lsp, elements, 2, 4);
    assertEquals(SchematicSnapshot.Status.COMPLETE, complete.status());
    assertEquals(2, complete.cells().size());
    elements.clear();
    assertEquals(2, complete.elements().size());
    assertThrows(UnsupportedOperationException.class, () -> complete.cells().clear());
    assertThrows(UnsupportedOperationException.class, () -> complete.cells().get("a").clear());
    var overRuns = SchematicSnapshot.collect(lsp, List.of(element("a"), element("b")), 2, 3);
    assertEquals(SchematicSnapshot.Status.LIMIT_EXCEEDED, overRuns.status());
    assertTrue(overRuns.elements().isEmpty());
    assertTrue(overRuns.cells().isEmpty());
    calls.set(0);
    var overElements = SchematicSnapshot.collect(lsp, List.of(element("a"), element("b")), 1, 4);
    assertEquals(SchematicSnapshot.Status.LIMIT_EXCEEDED, overElements.status());
    assertEquals(0, calls.get());
    var empty = server(calls, List.of());
    assertEquals(
        SchematicSnapshot.Status.COMPLETE,
        SchematicSnapshot.collect(empty, List.of(element("a"), element("b")), 2, 0).status());
    assertEquals(
        SchematicSnapshot.Status.LIMIT_EXCEEDED,
        SchematicSnapshot.collect(empty, List.of(element("a"), element("b")), 1, 0).status());
  }

  @Test
  void missingCellsStillConsumeElementBudget() {
    var calls = new AtomicInteger();
    var missing =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) -> {
                  calls.incrementAndGet();
                  return Optional.empty();
                });
    var elements = List.of(element("a"), element("b"));
    var result = SchematicSnapshot.collect(missing, elements, 2, 0);
    assertEquals(SchematicSnapshot.Status.COMPLETE, result.status());
    assertTrue(result.cells().isEmpty());
    assertEquals(2, calls.get());
    assertEquals(
        SchematicSnapshot.Status.LIMIT_EXCEEDED,
        SchematicSnapshot.collect(missing, elements, 1, 0).status());
    assertEquals(2, calls.get());
  }

  @Test
  void elementCellsAndSnapshotAreIsolatedFromMutableRunSource() {
    var runs = new ArrayList<Run>();
    runs.add(new Run(0, 0, 0, 1, "write", "stone"));
    var cells = new ElementCells("a", Map.of(), runs);
    var lsp =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) -> Optional.of(cells));
    var snapshot = SchematicSnapshot.collect(lsp, List.of(element("a")), 1, 1);
    runs.clear();
    assertEquals(1, snapshot.cells().get("a").size());
  }

  private static Element element(String name) {
    return new Element(name, "kind", "component", "site.ae", 0, 0, null);
  }

  private static LanguageServer server(AtomicInteger calls, List<Run> runs) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              if (method.getName().equals("elementCells")) {
                calls.incrementAndGet();
                return Optional.of(new ElementCells((String) args[0], Map.of(), runs));
              }
              throw new AssertionError(method.getName());
            });
  }
}
