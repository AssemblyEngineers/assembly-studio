package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer.Completion;
import org.assemblyengine.studio.lsp.LanguageServer.Completions;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Exit;
import org.assemblyengine.studio.lsp.LanguageServer.Kind;
import org.assemblyengine.studio.lsp.LanguageServer.Member;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.junit.jupiter.api.Test;

class ResultSnapshotTest {
  @Test
  void changingSourceCollectionsCannotChangeRecordedCellsOrTheirVersions() {
    var versions = new HashMap<>(Map.of("site.ae", 3));
    var run = new Run(0, 0, 0, 1, "adopt", null);
    var runs = new ArrayList<>(List.of(run));
    var snapshot = new ElementCells("yard", versions, runs);
    versions.put("site.ae", 4);
    runs.clear();
    assertEquals(Map.of("site.ae", 3), snapshot.versions());
    assertEquals(List.of(run), snapshot.runs());
    assertThrows(UnsupportedOperationException.class, () -> snapshot.versions().clear());
    assertThrows(UnsupportedOperationException.class, () -> snapshot.runs().clear());
  }

  @Test
  void completionAndKindSnapshotsKeepTheirContentsAfterTheProducerReusesItsLists() {
    var item = new Completion("yard", "element", "A yard", "kernel");
    var items = new ArrayList<>(List.of(item));
    var member = new Member("height", "integer", false, "Height");
    var members = new ArrayList<>(List.of(member));
    var completions = new Completions(items, null);
    var kind = new Kind("building", "kernel", "Building", members);
    items.clear();
    members.clear();
    assertEquals(List.of(item), completions.items());
    assertEquals(List.of(member), kind.members());
    assertThrows(UnsupportedOperationException.class, () -> completions.items().clear());
    assertThrows(UnsupportedOperationException.class, () -> kind.members().clear());
  }

  @Test
  void exitRetainsItsDiagnosticTailAfterTheProducerReusesTheBuffer() {
    var tail = new ArrayList<>(List.of("Connection refused"));
    var exit = new Exit("ae lsp", "/site", 1, tail);
    tail.set(0, "Another process");
    assertEquals(List.of("Connection refused"), exit.stderr());
    assertThrows(UnsupportedOperationException.class, () -> exit.stderr().clear());
  }
}
