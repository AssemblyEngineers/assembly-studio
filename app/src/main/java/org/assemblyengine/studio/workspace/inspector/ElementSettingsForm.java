package org.assemblyengine.studio.workspace.inspector;

import java.awt.BorderLayout;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.forms.DataFiles;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Form;
import org.jspecify.annotations.Nullable;

/// The Element tab's live settings form, and what each new one is built with.
///
/// Only one form is live. Replacing it disposes the old one after the new one has read its state. A
/// recompile can leave the element briefly without settings: its form is then retired, disposed but
/// kept, so the declaration that follows restores its disclosure state from it. The late
/// configuration below reaches the live form at once and every form built after it.
final class ElementSettingsForm {
  /// What a form reports to, and what it reads, beyond the form itself.
  interface Parts {
    /// Writes one setting of the form `owner` built for.
    void setMember(
        Form owner,
        String member,
        Optional<MemberValue> value,
        BooleanSupplier inputCurrent,
        Consumer<EditSaveProgress> progress,
        Consumer<MemberForm.Submission> done);

    /// The button that opens the finding blocking the element's settings, or null.
    @Nullable JButton blockingFindingAction(Retained retained);

    /// Listens to a new form before it is shown.
    void observe(MemberForm form);

    /// Whether an edit would be taken on behind the one already saving.
    default boolean queuesEdits() {
      return false;
    }
  }

  private final LanguageServer lsp;
  private final JPanel memberArea;
  private final ElementFacts facts;
  private final MessageSlots slots;
  private final Parts parts;
  private @Nullable MemberForm live;
  private @Nullable MemberForm retired;
  private MemberForm.@Nullable CellControls cellControls;
  @Nullable String assemblyName;
  private MemberForm.@Nullable ChoiceRepair choiceRepair;
  private @Nullable Span siteBounds;
  private @Nullable Supplier<String> gripFocusReason;
  private @Nullable BiFunction<Consumer<String>, Runnable, Registration> pickReference;
  private Function<Form, MemberForm.SettingPictures> pictures =
      form -> MemberForm.SettingPictures.NONE;
  private @Nullable Consumer<JComponent> focusRequest;
  private @Nullable Function<Path, DataFiles> dataFiles;
  private @Nullable ElementShapes shapes;
  private @Nullable ShapeDrawing drawing;

  ElementSettingsForm(
      LanguageServer lsp, JPanel memberArea, ElementFacts facts, MessageSlots slots, Parts parts) {
    this.lsp = lsp;
    this.memberArea = memberArea;
    this.facts = facts;
    this.slots = slots;
    this.parts = parts;
  }

  /// The form showing now, or null.
  @Nullable MemberForm live() {
    return live;
  }

  /// The form a successor restores from: the live one, or else the retired one.
  @Nullable MemberForm predecessor() {
    return live == null ? retired : live;
  }

  boolean hasForm() {
    return live != null || retired != null;
  }

  boolean displays(List<Member> members) {
    return live != null && live.displays(members);
  }

  /// Builds the form for `owner`, gives it `previous`'s state and then disposes the old form.
  void replace(
      Form owner,
      boolean repairable,
      @Nullable MemberForm previous,
      MemberPresentation.Provider presentations,
      Consumer<String> actions) {
    var binding = owner.binding();
    var elements = lsp.elements();
    var references =
        new MemberForm.References(
            binding.elements(),
            DesignNames.references(elements),
            pictures.apply(owner),
            pickReference,
            dataFiles == null ? null : dataFiles.apply(Path.of(owner.path())),
            DesignNames.spellings(elements, assemblyName));
    var form =
        MemberForm.elementSettings(
            binding.selected().members().members(),
            references,
            binding.readOnly(),
            (member, value, inputCurrent, done) ->
                setMember(owner, member, value, inputCurrent, done),
            actions,
            presentations,
            shapes,
            drawing,
            focusRequest,
            controls(binding.selected(), repairable),
            previous,
            assemblyName != null);
    form.queuesEdits(parts::queuesEdits);
    parts.observe(form);
    if (live != null) live.dispose();
    live = form;
    retired = null;
    facts.releaseActionSlot();
    DesignMessagePanel.replace(memberArea, content(form));
  }

  private void setMember(
      Form owner,
      String member,
      Optional<MemberValue> value,
      BooleanSupplier inputCurrent,
      Consumer<MemberForm.Submission> done) {
    // Save feedback goes to the form that was live when the edit was sent.
    var inputForm = live;
    parts.setMember(
        owner,
        member,
        value,
        inputCurrent,
        progress -> Objects.requireNonNull(inputForm).saveProgress(member, progress),
        done);
  }

  /// Disposes the live form. With `retain`, keeps it for the next declaration to restore from.
  void retire(boolean retain) {
    var previous = live;
    live = null;
    if (!retain) retired = null;
    else if (previous != null) retired = previous;
    if (previous != null) previous.dispose();
  }

  void dispose() {
    if (live != null) live.dispose();
  }

  private MemberForm.ElementControls controls(
      ElementInspector.MemberSelection selected, boolean repairable) {
    var reply = selected.members();
    return new MemberForm.ElementControls(
        "cells".equals(reply.element().kind()) ? cellControls : null,
        repairable ? parts.blockingFindingAction(reply.retained()) : null,
        repairable ? choiceRepair : null,
        siteBounds,
        gripFocusReason,
        facts::action,
        slots::mountSelectionStrip,
        selected::printUnavailable);
  }

  void useCellControls(MemberForm.CellControls controls) {
    cellControls = controls;
  }

  MemberForm.@Nullable CellControls cellControls() {
    return cellControls;
  }

  void onPickReference(BiFunction<Consumer<String>, Runnable, Registration> picker) {
    pickReference = picker;
    if (live != null) live.onPickReference(picker);
  }

  void configureShapes(ElementShapes shapes, ShapeDrawing drawing) {
    this.shapes = shapes;
    this.drawing = drawing;
  }

  void dataFiles(Function<Path, DataFiles> source) {
    dataFiles = source;
  }

  void focusRequest(Consumer<JComponent> request) {
    focusRequest = request;
  }

  void configureGripFocus(Supplier<String> reason) {
    gripFocusReason = reason;
    if (live != null) live.onGripFocus(reason);
  }

  void setSiteBounds(@Nullable Span bounds) {
    siteBounds = bounds;
    if (live != null) live.setSiteBounds(bounds);
  }

  /// @param current the installed form's state, or null when none is installed
  void pictures(Function<Form, MemberForm.SettingPictures> source, @Nullable Form current) {
    pictures = source;
    if (live != null && current != null) live.pictures(source.apply(current));
  }

  /// Only the live form is showing. Every form built later asks for the pictures of that moment.
  void refreshPictures() {
    if (live != null) live.refreshPictures();
  }

  void choiceRepair(MemberForm.@Nullable ChoiceRepair repair) {
    choiceRepair = repair;
    if (live != null) live.choiceRepair(repair);
  }

  boolean revealAddress(ShapeId address) {
    return live != null && live.revealAddress(address);
  }

  boolean runAddressAction(ShapeId address, String id) {
    return live != null && live.runAddressAction(address, id);
  }

  boolean revealShape(ShapeId id) {
    return live != null && live.revealShape(id);
  }

  void refreshDrawingAvailability() {
    if (live != null) live.refreshDrawingAvailability();
  }

  private static JComponent content(JComponent form) {
    var content = new StudioPanel(new BorderLayout());
    content.setOpaque(false);
    content.setBorder(Ui.pad(StudioTheme.px("space-4"), 0, 0, 0));
    content.add(form, BorderLayout.CENTER);
    return content;
  }
}
