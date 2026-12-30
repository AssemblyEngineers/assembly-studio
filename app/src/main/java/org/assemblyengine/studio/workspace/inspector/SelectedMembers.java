package org.assemblyengine.studio.workspace.inspector;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// What the selected element's members say that the selection hands on: how its solve stands, and
/// the data files the members name.
///
/// While the Inspector shows the selected element its reply answers, so the engine is asked once.
/// While it holds another one, the selected element's members are read here, and only once an
/// extension has asked for a data file or a loaded module could use the solve states. Such a read
/// starts after the events in hand, since a pick selects an element before the held pane turns to
/// it. Used on the event thread.
final class SelectedMembers {
  /// What a read was for. The same declaration in the same state answers the same.
  private record Asked(ElementFormState.Declaration declaration, ReadState state) {
    /// Whether the other read is of the same text, by the rule that keeps the Inspector's solve
    /// states: an unsaved keystroke alone changes neither the declaration nor the snapshot.
    boolean sameSolves(Asked other) {
      return declaration.equals(other.declaration)
          && state.connection() == other.state.connection()
          && state.snapshot().equals(other.state.snapshot());
    }
  }

  private final LanguageServer lsp;
  private final ElementSelection selection;
  private final Supplier<WorkspaceClient> workspace;
  private final Supplier<ReadState> readState;
  private final BooleanSupplier selectedIsShown;
  private final Runnable publish;
  private final MemberReads reads;
  private Consumer<Boolean> readEnded = failed -> {};
  private @Nullable Asked asked;
  private ElementFormState.@Nullable Read pending;
  // What the read made here found, or null while it has nothing that still holds.
  private ElementInspector.@Nullable SelectedReply apart;
  // The last read brought no reply, so the next ask or change reads again.
  private boolean unanswered;
  // The selected element's members could not be read, whoever read them.
  private boolean failed;
  private boolean dataFilesWanted;
  private boolean solvesWanted;
  private boolean scheduled;
  private boolean closed;

  /// @param workspace the client the Inspector reads with, or null while it has none
  /// @param selectedIsShown whether the Inspector shows the selected element
  /// @param publish has the Inspector say again which reply answers for the selection
  SelectedMembers(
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

  /// Hears each read made here end, and the Inspector's read of the selected element fail. The
  /// argument is true for a failure, once for each time the element stops being readable.
  void onReadEnded(Consumer<Boolean> listener) {
    readEnded = listener;
  }

  /// An extension has asked for a data file of the selected element.
  void dataFilesWanted() {
    if (dataFilesWanted && !unanswered) return;
    dataFilesWanted = true;
    publish.run();
  }

  /// A module is loaded that could use the solve states. Asked for on every look at the widget, so
  /// only the first ask reads: a failed read waits for a change, or it would be asked in a loop.
  void solvesWanted() {
    if (solvesWanted) return;
    solvesWanted = true;
    if (!selectedIsShown.getAsBoolean()) heldElsewhere();
  }

  /// Forgets what was read, since the selection has dropped what was published from it.
  void selectionChanged() {
    asked = null;
    pending = null;
    apart = null;
    unanswered = false;
    failed = false;
  }

  /// The Inspector shows the selected element. `reply` is its members reply, or null while it has
  /// none. The Inspector withdraws a reply about other text, so this one's solve states hold.
  void shown(WorkspaceClient.@Nullable Members reply) {
    asked = null;
    pending = null;
    apart = null;
    unanswered = false;
    var name = selection.current();
    if (name == null) return;
    var answer = reply != null && reply.element().name().equals(name) ? reply : null;
    selection.dataFiles(name, answer == null ? Map.of() : files(answer));
    // A caret back on the held element starts with no states, which no new read brings. Without a
    // reply nothing is said, so states of the same text outlast a form that is being rebuilt.
    if (answer != null) selection.solved(answer.solved());
  }

  /// The Inspector started to read the element it shows, which is the selected one.
  void shownReading() {
    failed = false;
  }

  /// The Inspector could not read the selected element.
  void shownFailed() {
    fail();
  }

  /// The Inspector holds another element than the selected one.
  void heldElsewhere() {
    if (!dataFilesWanted && !solvesWanted || scheduled) return;
    scheduled = true;
    SwingUtilities.invokeLater(() -> {
      scheduled = false;
      if (!closed && !selectedIsShown.getAsBoolean()) read();
    });
  }

  /// The reply read here, while the Inspector holds another element and it still holds.
  ElementInspector.@Nullable SelectedReply apart() {
    return apart;
  }

  /// Whether the last read of the selected element failed and no reply has replaced it.
  boolean failed() {
    return failed;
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
      selection.solved(Map.of());
      return;
    }
    var next = new Asked(ElementFormState.Declaration.of(element, state.connection()), state);
    if (next.equals(asked) && !unanswered) return;
    var source = state.elementSource(0);
    boolean sameInput =
        asked != null
            && asked.declaration().equals(next.declaration())
            && asked.state().elementSource(0).equals(source);
    // States of other text stop answering, as the Inspector's own do.
    if (asked != null && !asked.sameSolves(next)) {
      apart = null;
      failed = false;
      selection.solved(Map.of());
    }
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

  private void fail() {
    if (failed) return;
    failed = true;
    readEnded.accept(true);
  }

  private MemberReads.Replies replies() {
    return new MemberReads.Replies() {
      @Override
      public void loaded(ElementFormState.Read read, WorkspaceClient.Members reply) {
        reads.cache(read, reply);
        apart = new ElementInspector.SelectedReply(read.declaration().target(), reply);
        failed = false;
        // The files go first, so a module that asks for one while it hears the states finds it.
        selection.dataFiles(read.declaration().element().name(), files(reply));
        selection.solved(reply.solved());
        readEnded.accept(false);
      }

      @Override
      public void failed(ElementFormState.Read read, @Nullable DesignMessage problem) {
        // It is read again when a module next asks or the text changes. Nothing is published, so
        // what was read of the same text stays, and an engine that keeps failing is not asked in a
        // loop. No problem means the check moved on under the read, which is not a failure.
        unanswered = true;
        if (problem != null && apart == null) fail();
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
