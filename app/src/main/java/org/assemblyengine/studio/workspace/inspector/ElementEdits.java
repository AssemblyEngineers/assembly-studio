package org.assemblyengine.studio.workspace.inspector;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintRequest;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Form;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.MemberChange;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.MemberSelection;
import org.assemblyengine.studio.workspace.inspector.InspectorEdits.Failure;
import org.assemblyengine.studio.workspace.inspector.InspectorEdits.Request;
import org.jspecify.annotations.Nullable;

/// Turns the element form's submissions and the 3D grips' commits into edits, and keeps the notice
/// that offers to retry or recover a failed one.
///
/// A notice belongs to the request that began it. The element's notice also belongs to the
/// declaration shown when the request began, so a failure that arrives after the selection moved
/// offers nothing. A grip's completion may reveal an address only in the declaration that owned its
/// write.
final class ElementEdits {
  private static final String DEMO_VALUE_UNAVAILABLE =
      "The demo has no recorded edit for this value. Open a local site to edit it.";

  /// What the Inspector knows about the element shown, which an edit reads when it starts.
  interface Place {
    /// The selected address, or null.
    @Nullable ShapeId address();

    /// Whether the form's declaration is still the one the language server lists.
    boolean currentDeclaration();

    MemberPresentation presentation(Member member);

    /// Shows the setting at `address` after a failed edit, reading it again.
    void goToSetting(ShapeId address);

    /// Makes the reading that a waiting edit put off, if it did.
    void resumeReading();
  }

  private final InspectorEdits edits;
  private final ElementFormState forms;
  private final LanguageServer lsp;
  private final SettingsAccess access;
  private final Place place;
  private final EditNotice notice = new EditNotice();
  boolean assembly;
  private @Nullable WorkspaceClient workspace;
  private @Nullable EditSource completingShapeWrite;
  private Consumer<String> designEdited = text -> {};
  private Consumer<String> withdrawn = text -> {};
  private @Nullable String announced;
  private Consumer<MemberChange> memberWritten = edit -> {};
  private Consumer<EditSaveProgress> previewSaving = progress -> {};
  private boolean closed;

  ElementEdits(
      InspectorEdits edits,
      ElementFormState forms,
      LanguageServer lsp,
      SettingsAccess access,
      Place place) {
    this.edits = edits;
    this.forms = forms;
    this.lsp = lsp;
    this.access = access;
    this.place = place;
  }

  /// The client that prints values. The pane is built before it has one.
  void useWorkspace(@Nullable WorkspaceClient workspace) {
    this.workspace = workspace;
  }

  /// The element's edit notice, which the Inspector mounts under the element's facts.
  EditNotice notice() {
    return notice;
  }

  void onDesignEdit(Consumer<String> listener) {
    designEdited = listener;
  }

  void onMemberWritten(Consumer<MemberChange> listener) {
    memberWritten = listener;
  }

  void onPreviewSaving(Consumer<EditSaveProgress> show) {
    previewSaving = show;
  }

  /// @param listener takes down an announced success that a later refusal would contradict
  void onDesignEditWithdrawn(Consumer<String> listener) {
    withdrawn = listener;
  }

  /// Tells the host that the design was edited, in the words the undo history uses.
  void announce(String text) {
    designEdited.accept(text);
  }

  @Nullable String cancelUnavailable() {
    return edits.canCancel() ? null : "No edit is waiting for the engine.";
  }

  void cancel() {
    edits.cancel();
  }

  /// Whether a revealed address belongs to the declaration shown. A grip's completion can reveal a
  /// bare address after the selection moved, and only the declaration that owned the write may.
  boolean ownsCompletingWrite() {
    return completingShapeWrite == null || forms.owns(completingShapeWrite);
  }

  /// Commits a grip's move or resize of `address`, telling the host what changed.
  void commit(
      ShapeId address,
      MemberValue value,
      BooleanSupplier unchanged,
      Consumer<@Nullable String> done) {
    var publication = forms.publication();
    if (publication == null) {
      done.accept("No element selected");
      return;
    }
    var reply = publication.members().members();
    String act = gripAct(address, writtenMemberValue(reply, address.member()), value);
    String label = memberEditName(reply, address);
    commit(
        address,
        value,
        act,
        unchanged,
        failure -> {
          if (failure == null)
            designEdited.accept(
                label
                    + (act.equals("Resize") ? " resized. " : " moved. ")
                    + Actions.designUndoHint());
          done.accept(failure);
        });
  }

  private static String gripAct(ShapeId address, @Nullable MemberValue prior, MemberValue value) {
    if (!(gripValue(address, prior) instanceof MemberValue.BoxValue before)
        || !(gripValue(address, value) instanceof MemberValue.BoxValue after)) return "Move";
    var a = before.span();
    var b = after.span();
    return a.max().x() - a.min().x() == b.max().x() - b.min().x()
            && a.max().y() - a.min().y() == b.max().y() - b.min().y()
            && a.max().z() - a.min().z() == b.max().z() - b.min().z()
        ? "Move"
        : "Resize";
  }

  private static @Nullable MemberValue gripValue(ShapeId address, @Nullable MemberValue member) {
    if (address.field() == null) return member;
    if (!(member instanceof MemberValue.RecordsValue rows)
        || address.row() < 0
        || address.row() >= rows.rows().size()) return null;
    return rows.rows().get(address.row()).get(address.field());
  }

  /// Commits `value` at `address` under the history name `act` and the address's label.
  void commit(
      ShapeId address,
      MemberValue value,
      String act,
      BooleanSupplier unchanged,
      Consumer<@Nullable String> done) {
    var publication = forms.publication();
    if (publication == null) {
      done.accept("No element selected");
      return;
    }
    var selected = publication.members();
    var member = address.member();
    var label = memberEditName(selected.members(), address);
    var request = memberRequest(selected, member, Optional.of(value));
    edits.start(
        new Request(
            publication.source(),
            () -> forms.ownsInput(publication) && unchanged.getAsBoolean(),
            editUnavailable(selected, request),
            label,
            act + " " + label,
            null,
            () ->
                MemberPrint.print(
                    client(),
                    request,
                    selected.members().members(),
                    MemberPresentation.from(selected.members()))),
        previewSaving,
        failure -> {
          if (failure == null) memberWritten(selected.members(), member, value);
          finishShapeWrite(publication.source(), done, failure);
        });
  }

  private void finishShapeWrite(
      EditSource source, Consumer<@Nullable String> done, @Nullable Failure failure) {
    // The drawing can reveal a bare address synchronously from its completion callback. Scope
    // that address to the declaration that owned the edit, even if the write outlives selection.
    var previous = completingShapeWrite;
    completingShapeWrite = source;
    try {
      done.accept(failure == null ? null : failure.message());
    } finally {
      completingShapeWrite = previous;
    }
  }

  /// Writes the form's `value` for `member`. A refusal answers `done` before this returns.
  ///
  /// @param progress shows save progress on the form that submitted the value
  void setMember(
      Form owner,
      String member,
      Optional<MemberValue> value,
      BooleanSupplier inputCurrent,
      Consumer<EditSaveProgress> progress,
      Consumer<MemberForm.Submission> done) {
    if (!forms.owns(owner)) {
      done.accept(MemberForm.Submission.NOT_APPLIED);
      return;
    }
    var binding = owner.binding();
    var selected = binding.selected();
    var reply = selected.members();
    var label = memberEditName(reply, member);
    var address = memberEditAddress(member);
    var request = memberRequest(selected, member, value);
    var unavailable = recordedValueUnavailable(request);
    if (unavailable != null) {
      notice.clear();
      done.accept(new MemberForm.Submission(false, unavailable));
      return;
    }
    boolean useSiteValue =
        value.isEmpty()
            && reply.members().stream()
                .filter(m -> m.name().equals(member))
                .anyMatch(m -> place.presentation(m).inherits().isPresent());
    if (!edits.busy() || edits.queues()) forms.retainDraft(owner);
    var shown = owner.seen().of(member, Optional.ofNullable(writtenMemberValue(reply, member)));
    var print =
        new WaitingPrint(
            lsp,
            label,
            List.of(owner, member),
            binding.source(),
            () ->
                MemberPrint.print(
                    client(), request, reply.members(), MemberPresentation.from(reply)),
            new ElementReprint(lsp, client(), access, selected, member, shown, value, label));
    edit(
        notice,
        new Request(
            binding.source(),
            () -> (print.held() || forms.ownsInput(owner, binding)) && inputCurrent.getAsBoolean(),
            binding.readOnly() == null
                ? selected.printUnavailable(member, value.isEmpty())
                : binding.readOnly(),
            label,
            useSiteValue
                ? (assembly ? "Use assembly value for " : "Use site value for ") + label
                : "Set " + label,
            useSiteValue
                ? label
                    + (assembly ? " uses the assembly value again." : " uses the site value again.")
                : label + " updated.",
            print,
            print),
        progress,
        () -> place.goToSetting(address),
        reply.element().name(),
        result -> {
          if (result == MemberForm.Submission.APPLIED) {
            owner.seen().saved(member, value);
            forms.accepted(owner, binding);
            memberWritten(reply, member, value.orElse(null));
          }
          done.accept(result);
        });
  }

  /// Runs one settings edit whose failure `notice` offers to retry or recover.
  ///
  /// @param subject what was edited, to name it when `notice` can no longer be seen
  void edit(
      EditNotice notice,
      Request request,
      Consumer<EditSaveProgress> progress,
      Runnable goToSetting,
      String subject,
      Consumer<MemberForm.Submission> done) {
    beginSettingEdit(notice, request);
    edits.start(
        request,
        progress,
        failure -> {
          if (failure == null) {
            if (ownsNotice(notice, request)) notice.clear();
            done.accept(MemberForm.Submission.APPLIED);
            if (!closed) announceSaved(request.success() + " " + Actions.designUndoHint());
          } else {
            done.accept(
                request.held()
                    ? MemberForm.Submission.NOT_APPLIED_AFTER_WAITING
                    : MemberForm.Submission.NOT_APPLIED);
            report(notice, request, failure, goToSetting, subject);
          }
          place.resumeReading();
        });
  }

  private void announceSaved(String text) {
    announced = text;
    designEdited.accept(text);
  }

  /// Says why an edit wasn't made, next to what was edited while that is shown.
  private void report(
      EditNotice notice, Request request, Failure failure, Runnable goToSetting, String subject) {
    if (InspectorEdits.silent(failure) || closed) return;
    if (announced != null) withdrawn.accept(announced);
    announced = null;
    if (!onShow(notice, request) || !notice.claim(request)) {
      designEdited.accept(subject + ": " + failure.message());
      return;
    }
    var retry = failure.retry();
    notice.recover(
        failure,
        () -> retry != null && retry.current(),
        () -> {
          if (retry != null && ownsNotice(notice, request))
            retry.run(() -> beginSettingEdit(notice, request));
        },
        () -> {
          if (!ownsNotice(notice, request)) return;
          notice.clear();
          goToSetting.run();
        });
  }

  private void beginSettingEdit(EditNotice notice, Request request) {
    StudioDiagnostics.interaction(StudioDiagnostics.Interaction.INSPECTOR_EDIT);
    if (!edits.busy()) notice.begin(request);
  }

  private boolean ownsNotice(EditNotice notice, Request request) {
    return !closed && notice.owns(request) && onShow(notice, request);
  }

  private boolean onShow(EditNotice notice, Request request) {
    return notice != this.notice || forms.owns(request.source()) && place.currentDeclaration();
  }

  /// Whether the host could print block `id` for the selected element.
  boolean canChooseBlock(MemberSelection selected, String id) {
    return client()
        .canPrint(memberRequest(selected, "block", Optional.of(new MemberValue.TextValue(id))));
  }

  private void memberWritten(
      WorkspaceClient.Members input, String name, @Nullable MemberValue next) {
    var prior = writtenMemberValue(input, name);
    if (!Objects.equals(prior, next))
      memberWritten.accept(new MemberChange(input.element().name(), name, prior, next));
  }

  private static @Nullable MemberValue writtenMemberValue(
      WorkspaceClient.Members input, String name) {
    return input.members().stream()
        .filter(member -> member.name().equals(name))
        .findFirst()
        .flatMap(Member::written)
        .map(Member.Written::value)
        .orElse(null);
  }

  private static PrintRequest memberRequest(
      MemberSelection selected, String member, Optional<MemberValue> value) {
    return new PrintRequest(
        selected.target(), member, value, Optional.of(selected.members().retained().snapshot()));
  }

  private @Nullable String editUnavailable(MemberSelection selected, PrintRequest request) {
    var reason = access.readOnly(selected);
    if (reason != null) return reason;
    var unavailable = selected.printUnavailable(request.member(), request.value().isEmpty());
    return unavailable == null ? recordedValueUnavailable(request) : unavailable;
  }

  /// Members are read through the workspace, so anything that acts on them has one.
  private WorkspaceClient client() {
    return Objects.requireNonNull(workspace);
  }

  private @Nullable String recordedValueUnavailable(PrintRequest request) {
    return !client().canPrint(request) ? DEMO_VALUE_UNAVAILABLE : null;
  }

  private String memberEditName(WorkspaceClient.Members reply, String member) {
    return memberEditName(reply, memberEditAddress(member));
  }

  private String memberEditName(WorkspaceClient.Members reply, ShapeId target) {
    return MemberNames.address(
        reply,
        target,
        name -> lsp.elements().stream().anyMatch(element -> element.name().equals(name)));
  }

  private ShapeId memberEditAddress(String member) {
    var address = place.address();
    return address != null && member.equals(address.member())
        ? address
        : new ShapeId(member, -1, null);
  }

  /// Drops what late edits would still announce or offer. Edits in flight answer once, now.
  void close() {
    closed = true;
    edits.close();
  }
}
