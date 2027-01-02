package org.assemblyengine.studio.workspace.inspector;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintRequest;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintResult;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.MemberSelection;

/// Prints a held element edit from the design as it is after the check, on the element it was made
/// on and only while the setting the person saw there still stands.
record ElementReprint(
    LanguageServer lsp,
    WorkspaceClient workspace,
    SettingsAccess access,
    MemberSelection seen,
    String member,
    Supplier<Optional<MemberValue>> shown,
    Optional<MemberValue> value,
    String label)
    implements Function<EditSource, CompletableFuture<PrintResult>> {
  @Override
  public CompletableFuture<PrintResult> apply(EditSource source) {
    var element = seen.members().element();
    var found =
        ElementFormState.resolve(lsp.elements(), element.name(), Path.of(seen.target().path()))
            .element();
    if (found == null
        || !found.kind().equals(element.kind())
        || !found.component().equals(element.component()))
      return WaitingPrint.refused(
          label + " wasn’t updated because " + element.name() + " was removed or renamed.");
    var target = ElementFormState.Declaration.of(found, source.connection()).target();
    return workspace
        .members(target.path(), target.start(), source.snapshot().orElse(null))
        .thenComposeAsync(reply -> print(target, reply), SwingUtilities::invokeLater);
  }

  private CompletableFuture<PrintResult> print(
      WorkspaceClient.ElementTarget target, WorkspaceClient.Members reply) {
    var saw = named(seen.members());
    var now = named(reply);
    if (saw.isEmpty()
        || now.isEmpty()
        || !SeenValues.stands(
            saw.get(),
            seen.members().presentation().get(member),
            shown.get(),
            now.get(),
            reply.presentation().get(member)))
      return WaitingPrint.refused(label + " wasn’t updated because the design changed.");
    var selection =
        new MemberSelection(
            target,
            reply,
            SettingsAccess.locked(target.path()) || access.outdated(reply.retained()),
            MemberPrints.read(workspace, target, reply));
    var reason = access.readOnly(selection);
    if (reason == null) reason = selection.printUnavailable(member, value.isEmpty());
    if (reason != null) return WaitingPrint.refused(reason);
    var request = new PrintRequest(target, member, value, Optional.of(reply.retained().snapshot()));
    return MemberPrint.print(workspace, request, reply.members(), MemberPresentation.from(reply));
  }

  private Optional<Member> named(WorkspaceClient.Members members) {
    return members.members().stream().filter(each -> each.name().equals(member)).findFirst();
  }
}
