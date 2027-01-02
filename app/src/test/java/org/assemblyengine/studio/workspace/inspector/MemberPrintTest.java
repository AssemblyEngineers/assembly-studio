package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintRequest;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.junit.jupiter.api.Test;

/// An older engine answers a print with the whole settings block in canonical form. The Inspector
/// rewrites only that one case into an edit of the written value, so applying it never touches the
/// value's siblings.
class MemberPrintTest {
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String URI = Path.of("piece.ae").toAbsolutePath().toUri().toString();

  /// The written value `rise: 3` sits on line 2, characters 8 to 9.
  private static final Range VALUE = new Range(new Position(2, 8), new Position(2, 9));

  private static final Range BLOCK = new Range(new Position(1, 0), new Position(3, 1));

  @Test
  void aSingleCanonicalBlockAroundTheValueBecomesAnEditOfTheValueAlone() {
    var channel = new Channel(reply("4", List.of(edit(BLOCK, "piece {\n  rise: 4\n}"))));

    var print = print(channel).join();

    var file = (WorkspaceEdit.FileEdit) print.edit().changes().getFirst();
    assertEquals(1, print.edit().changes().size());
    assertEquals(List.of(new WorkspaceEdit.TextEdit(VALUE, "4")), file.edits());
    assertEquals(Optional.of("4"), print.text());
  }

  @Test
  void anEditThatAlreadyWritesOnlyTheValueIsKeptAsTheEngineGaveIt() {
    // The print contract allows one edit per reply. A newer engine edits the value itself, and its
    // range is kept even where it differs from the range the member reply gave.
    var exact = new Range(new Position(2, 8), new Position(2, 10));
    var channel = new Channel(reply("4", List.of(edit(exact, "4"))));

    var file = (WorkspaceEdit.FileEdit) print(channel).join().edit().changes().getFirst();

    assertEquals(List.of(new WorkspaceEdit.TextEdit(exact, "4")), file.edits());
  }

  @Test
  void aBlockThatDoesNotEncloseTheValueIsKeptAsTheEngineGaveIt() {
    var elsewhere = new Range(new Position(6, 0), new Position(8, 1));
    var channel = new Channel(reply("4", List.of(edit(elsewhere, "piece {\n  rise: 4\n}"))));

    var file = (WorkspaceEdit.FileEdit) print(channel).join().edit().changes().getFirst();

    assertEquals(
        List.of(new WorkspaceEdit.TextEdit(elsewhere, "piece {\n  rise: 4\n}")), file.edits());
  }

  @Test
  void cancellingTheRewrittenPrintCancelsTheEnginePrint() {
    var channel = new Channel(new CompletableFuture<>());

    print(channel).cancel(false);

    assertTrue(channel.prints.getFirst().isCancelled());
  }

  @Test
  void aRefusedRowReachesThePersonWithTheFieldToCorrect() throws Exception {
    var refusal =
        new ServeRefusal(-32602, "Invalid value", Map.of("member", "trims", "type", "RECORDS"));
    var channel = new Channel(CompletableFuture.failedFuture(refusal));
    var outcomes = new ArrayList<InspectorEdits.Failure>();

    SwingUtilities.invokeAndWait(() -> {
      var edits = new InspectorEdits(source -> true);
      edits.writeWith((edit, title, done) -> {});
      edits.start(
          new InspectorEdits.Request(
              new EditSource(1, 0, Optional.empty(), Map.of()),
              () -> true,
              null,
              "Trims",
              "Set Trims",
              null,
              () -> printTrim(channel, "Oak Planks")),
          progress -> {},
          outcomes::add);
    });
    SwingUtilities.invokeAndWait(() -> {});

    assertEquals(
        "Trims wasn’t saved. Trim 1: Block must be a resource id, such as minecraft:stone.",
        outcomes.getFirst().message());
    assertTrue(outcomes.getFirst().details().contains("-32602"), outcomes.getFirst().details());
  }

  private static CompletableFuture<WorkspaceClient.PrintResult> printTrim(
      Channel channel, String block) {
    var field = new Member.Field("block", MemberType.RESOURCE_ID, true, List.of());
    var member =
        new Member("trims", MemberType.RECORDS, false, List.of(), List.of(field), Optional.empty());
    var rows =
        new MemberValue.RecordsValue(List.of(Map.of("block", new MemberValue.TextValue(block))));
    var target = new WorkspaceClient.ElementTarget("piece.ae", new Position(1, 0));
    return MemberPrint.print(
        new WorkspaceClient(channel),
        PrintRequest.set(target, "trims", rows).at(SNAPSHOT),
        List.of(member),
        MemberPresentation::fallback);
  }

  private static CompletableFuture<WorkspaceClient.PrintResult> print(Channel channel) {
    var member =
        new Member(
            "rise",
            MemberType.INTEGER,
            false,
            List.of(),
            List.of(),
            Optional.of(new Member.Written(new MemberValue.IntegerValue(3), VALUE)));
    var target = new WorkspaceClient.ElementTarget("piece.ae", new Position(1, 0));
    var request = PrintRequest.set(target, "rise", new MemberValue.IntegerValue(4)).at(SNAPSHOT);
    return MemberPrint.print(
        new WorkspaceClient(channel), request, List.of(member), MemberPresentation::fallback);
  }

  private static Map<String, Object> edit(Range range, String text) {
    return Map.of("range", range(range), "newText", text);
  }

  private static CompletableFuture<Object> reply(String text, List<Map<String, Object>> edits) {
    var document = new LinkedHashMap<String, Object>();
    document.put("uri", URI);
    document.put("version", null);
    Object json =
        Map.of(
            "compile",
            1L,
            "snapshot",
            SNAPSHOT,
            "versions",
            Map.of(),
            "stale",
            false,
            "text",
            text,
            "edit",
            Map.of("documentChanges", List.of(Map.of("textDocument", document, "edits", edits))));
    return CompletableFuture.completedFuture(json);
  }

  private static Map<String, Object> range(Range range) {
    return Map.of("start", position(range.start()), "end", position(range.end()));
  }

  private static Map<String, Object> position(Position position) {
    return Map.of("line", position.line(), "character", position.character());
  }

  private static final class Channel implements ServeChannel {
    final List<CompletableFuture<Object>> prints = new ArrayList<>();
    private final CompletableFuture<Object> answer;

    Channel(CompletableFuture<Object> answer) {
      this.answer = answer;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      assertEquals(WorkspaceClient.PRINT_METHOD, method);
      prints.add(answer);
      return answer;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }
}
