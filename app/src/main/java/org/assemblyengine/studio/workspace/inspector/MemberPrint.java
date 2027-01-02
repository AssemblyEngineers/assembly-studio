package org.assemblyengine.studio.workspace.inspector;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintRequest;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// Prints one setting's value as the engine writes it, as an edit of that value alone.
final class MemberPrint {
  private MemberPrint() {}

  /// Older engines return a canonical block. The member reply already identifies the written value,
  /// so a single-edit block that encloses it is rewritten to replace only that value, and the
  /// transaction never has to touch siblings. Any other reply is returned as the engine gave it.
  /// Cancelling the returned future cancels the engine's print.
  ///
  /// @param presentations how the declarations are labeled, to name what the engine refused
  static CompletableFuture<WorkspaceClient.PrintResult> print(
      WorkspaceClient workspace,
      PrintRequest request,
      List<Member> declarations,
      MemberPresentation.Provider presentations) {
    var print = print(workspace, request, declarations);
    var sentence =
        declarations.stream()
            .filter(member -> member.name().equals(request.member()))
            .findFirst()
            .flatMap(member ->
                request.value().map(value -> MalformedId.in(value, member, presentations)))
            .orElse(null);
    if (sentence == null) return print;
    var explained =
        print.exceptionallyCompose(
            failure -> CompletableFuture.failedFuture(MalformedId.explain(failure, sentence)));
    explained.whenComplete((result, failure) -> {
      if (explained.isCancelled()) print.cancel(false);
    });
    return explained;
  }

  private static CompletableFuture<WorkspaceClient.PrintResult> print(
      WorkspaceClient workspace, PrintRequest request, List<Member> declarations) {
    var written =
        declarations.stream()
            .filter(member -> member.name().equals(request.member()))
            .findFirst()
            .flatMap(Member::written)
            .orElse(null);
    var result = workspace.print(request);
    if (written == null || request.value().isEmpty()) return result;
    var rewritten =
        result.thenApply(print -> {
          if (print.text().isEmpty()
              || print.edit().changes().size() != 1
              || !(print.edit().changes().getFirst() instanceof WorkspaceEdit.FileEdit file)
              || file.edits().size() != 1) return print;
          var replacement = file.edits().getFirst();
          if (replacement.newText().equals(print.text().orElseThrow())) return print;
          var block = replacement.range();
          var value = written.range();
          if (value == null
              || before(value.start(), block.start())
              || before(block.end(), value.end())) return print;
          return new WorkspaceClient.PrintResult(
              print.retained(),
              print.text(),
              new WorkspaceEdit(
                  List.of(
                      new WorkspaceEdit.FileEdit(
                          file.uri(),
                          file.version(),
                          List.of(
                              new WorkspaceEdit.TextEdit(value, print.text().orElseThrow()))))));
        });
    rewritten.whenComplete((print, failure) -> {
      if (rewritten.isCancelled()) result.cancel(false);
    });
    return rewritten;
  }

  private static boolean before(WorkspaceEdit.Position a, WorkspaceEdit.Position b) {
    return a.line() < b.line() || a.line() == b.line() && a.character() < b.character();
  }
}
