package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.serve.WorkspaceClient.GroupTarget;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintRequest;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordedPrintAvailabilityTest {
  private static final Path RECORDINGS = Path.of(System.getProperty("studio.root"), "demo/serve");
  private static final ElementTarget DECK = new ElementTarget("decks.ae", new Position(0, 0));
  private static final PrintRequest GRADE =
      PrintRequest.set(DECK, "grade", new MemberValue.NumberValue("6.50"));
  private static final PrintRequest ANOTHER_GRADE =
      PrintRequest.set(DECK, "grade", new MemberValue.NumberValue("7"));

  @Test
  void availabilityDistinguishesRecordedSuccessFromAnAlternativeValueAndFromARefusal()
      throws Exception {
    var recorded = new RecordedServe(RECORDINGS);
    var client = new WorkspaceClient(recorded, recorded::supportsPrint);
    assertTrue(client.canPrint(GRADE));
    assertEquals("6.5", client.print(GRADE).get(5, TimeUnit.SECONDS).text().orElseThrow());
    assertFalse(client.canPrint(ANOTHER_GRADE));
    assertFalse(client.canPrint(PrintRequest.remove(DECK, "grade")));
    assertFalse(client.canPrintSet(DECK, "grade", "0".repeat(64)));
    assertTrue(client.canPrint(PrintRequest.remove(new GroupTarget("corridor"), "style")));
    assertTrue(new WorkspaceClient(recorded).canPrint(ANOTHER_GRADE));
  }

  @Test
  void aWriteIsIndexedByItsRetainedDeclarationAndARefusalShadowsDuplicateSuccess(
      @TempDir Path recordings) throws Exception {
    var original = new RecordedServe(RECORDINGS);
    var result =
        original.request(WorkspaceClient.PRINT_METHOD, GRADE.toJson()).get(5, TimeUnit.SECONDS);
    var snapshot = Json.object(result).get("snapshot").toString();
    var success = GRADE.at(snapshot);
    var refusal = ANOTHER_GRADE.at(snapshot);
    var removal = PrintRequest.remove(DECK, "lift").at(snapshot);

    Files.writeString(
        recordings.resolve("prints.jsonl"),
        reply(success, "result", result)
            + reply(refusal, "error", Map.of("code", -32602, "message", "Invalid value"))
            + reply(refusal, "result", result)
            + reply(removal, "result", result));
    var recorded = new RecordedServe(recordings);
    var client = new WorkspaceClient(recorded, recorded::supportsPrint);

    assertTrue(client.canPrintSet(DECK, "grade", snapshot));
    assertTrue(client.canPrint(success));
    assertFalse(client.canPrint(refusal));
    assertFalse(
        client.canPrintSet(new ElementTarget("unrelated.ae", DECK.start()), "grade", snapshot));
    assertFalse(client.canPrintSet(DECK, "lift", snapshot));
    assertTrue(client.canPrint(removal));
  }

  private static String reply(PrintRequest request, String outcome, Object reply) {
    return Json.encode(
            Map.of(
                "method", WorkspaceClient.PRINT_METHOD, "params", request.toJson(), outcome, reply))
        + "\n";
  }
}
