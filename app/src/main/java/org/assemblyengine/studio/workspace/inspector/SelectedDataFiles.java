package org.assemblyengine.studio.workspace.inspector;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// The data files that the selected element's members name, which the selection hands to
/// extensions.
///
/// While the Inspector shows the selected element its reply answers, so the engine is asked once.
/// While it holds another one, the selected element's members are read the same way, and only once
/// an extension has asked for a data file. Such a read starts after the events in hand, since a
/// pick selects an element before the held pane turns to it. Used on the event thread.
final class SelectedDataFiles {
  /// What a read was for. The same declaration in the same state answers the same.
  private record Asked(ElementFormState.Declaration declaration, ReadState state) {}

  private final LanguageServer lsp;
  private final ElementSelection selection;
  private final Supplier<WorkspaceClient> workspace;
  private final Supplier<ReadState> readState;
  private final BooleanSupplier selectedIsShown;
  private final Runnable publish;
  private final MemberReads reads;
  private Asked asked;
  private ElementFormState.Read pending;
  // The last read failed, so the next request for a data file reads again.
  private boolean unanswered;
  private boolean wanted;
  private boolean scheduled;
  private boolean closed;

  /// @param workspace the client the Inspector reads with, or null while it has none
  /// @param selectedIsShown whether the Inspector shows the selected element
  /// @param publish has the Inspector say again which reply answers for the selection
  SelectedDataFiles(
      LanguageServer lsp,
      ElementSelection selection,
      Supplier<WorkspaceClient> workspace,
      Supplier<ReadState> readState,
      BooleanSupplier selectedIsShown,
      Runnable publish) {
    this.lsp = lsp;
    this.selection = selection;
    this.workspace = workspace;
    this.readState = readState;
    this.selectedIsShown = selectedIsShown;
    this.publish = publish;
    reads = new MemberReads(lsp, this::current, replies());
  }

  /// An extension has asked for a data file of the selected element.
  void wanted() {
    if (wanted && !unanswered) return;
    wanted = true;
    publish.run();
  }

  /// Forgets what was read, since the selection has dropped what was published from it.
  void selectionChanged() {
    asked = null;
    pending = null;
    unanswered = false;
  }

  /// The Inspector shows the selected element. `members` is its reply, or null while it has none.
  void shown(WorkspaceClient.Members members) {
    selectionChanged();
    var name = selection.current();
    if (name == null) return;
    selection.dataFiles(
        name,
        members == null || !members.element().name().equals(name) ? Map.of() : files(members));
  }

  /// The Inspector holds another element than the selected one.
  void heldElsewhere() {
    if (!wanted || scheduled) return;
    scheduled = true;
    SwingUtilities.invokeLater(() -> {
      scheduled = false;
      if (!closed && !selectedIsShown.getAsBoolean()) read();
    });
  }

  private void read() {
    var name = selection.current();
    if (name == null) return;
    var state = readState.get();
    var client = workspace.get();
    var element =
        client == null || LocalScene.Gate.engine(lsp, state.trusted()) != null
            ? null
            : ElementFormState.resolve(lsp.elements(), name, selection.file()).element();
    if (element == null) {
      selectionChanged();
      selection.dataFiles(name, Map.of());
      return;
    }
    var next = new Asked(ElementFormState.Declaration.of(element, state.connection()), state);
    if (next.equals(asked)) return;
    var source = state.elementSource(0);
    boolean sameInput =
        asked != null
            && asked.declaration().equals(next.declaration())
            && asked.state().elementSource(0).equals(source);
    // A reply about other text may name another file, so it stops answering at once.
    if (!sameInput) selection.dataFiles(name, Map.of());
    if (state.checking()) return;
    asked = next;
    unanswered = false;
    pending = new ElementFormState.Read(next.declaration(), source);
    reads.invalidate(state, false);
    reads.load(pending, client);
  }

  private boolean current(ElementFormState.Read read) {
    return read == pending && read.source().current(lsp) && !selectedIsShown.getAsBoolean();
  }

  private MemberReads.Replies replies() {
    return new MemberReads.Replies() {
      @Override
      public void loaded(ElementFormState.Read read, WorkspaceClient.Members reply) {
        reads.cache(read, reply);
        selection.dataFiles(read.declaration().element().name(), files(reply));
      }

      @Override
      public void failed(ElementFormState.Read read, DesignMessage problem) {
        // Forgotten, so that it is read again when a module next asks. Nothing is published, so no
        // listener is told and an engine that keeps failing is not asked in a loop.
        asked = null;
        unanswered = true;
      }

      @Override
      public void retry(ElementFormState.Read read) {
        // Nothing shows the failure, so nothing offers to retry it.
      }
    };
  }

  /// The members of `reply` that name a data file, written, inherited or taken by default.
  private static Map<String, String> files(WorkspaceClient.Members reply) {
    var files = new LinkedHashMap<String, String>();
    for (var member : reply.members())
      if (member.type() == MemberType.DATA_FILE
          && reply.effective(member).orElse(null) instanceof MemberValue.TextValue value)
        files.put(member.name(), value.text());
    return files;
  }

  void close() {
    closed = true;
    reads.close();
  }
}
