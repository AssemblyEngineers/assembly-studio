package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintResult;
import org.junit.jupiter.api.Test;

/// A caller waiting on an Inspector save hears exactly one outcome, even when the Inspector closes.
class InspectorEditsTest {
  private static final ElementInspector.EditSource SOURCE =
      new ElementInspector.EditSource(1, 0, Optional.empty(), Map.of());

  @Test
  void closingWhileTheEngineIsPrintingAnswersOnceAndCancelsThePrint() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var edits = new InspectorEdits(source -> true);
      var print = new CompletableFuture<PrintResult>();
      var outcomes = new ArrayList<InspectorEdits.Failure>();
      edits.start(request(print), progress -> {}, outcomes::add);
      edits.close();
      edits.close();
      assertEquals(1, outcomes.size());
      assertTrue(outcomes.getFirst().message().startsWith("The Inspector closed"));
      assertTrue(print.isCancelled());
    });
  }

  @Test
  void closingWhileTheEditorWritesAnswersOnceAndIgnoresTheLateOutcome() throws Exception {
    var written = new ArrayList<Consumer<WorkspaceEditApplier.Outcome>>();
    var outcomes = new ArrayList<InspectorEdits.Failure>();
    var edits = new InspectorEdits[1];
    SwingUtilities.invokeAndWait(() -> {
      edits[0] = new InspectorEdits(source -> true);
      edits[0].writeWith((edit, title, done) -> written.add(done));
      edits[0].start(
          request(CompletableFuture.completedFuture(new PrintResult(null, Optional.empty(), null))),
          progress -> {},
          outcomes::add);
    });
    // The printed reply is delivered on a later turn of the event thread.
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, written.size());
      edits[0].close();
      written.getFirst().accept(new WorkspaceEditApplier.Refused("Late", null, null));
      assertEquals(1, outcomes.size());
      assertTrue(outcomes.getFirst().message().startsWith("The Inspector closed"));
    });
  }

  private static InspectorEdits.Request request(CompletableFuture<PrintResult> print) {
    return new InspectorEdits.Request(
        SOURCE, () -> true, null, "Height", "Set height", "Height updated.", () -> print);
  }
}
