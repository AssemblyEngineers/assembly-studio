package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.awt.BorderLayout;
import java.awt.Component;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.editor.EditorElementRename;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.ElementRename;
import org.assemblyengine.studio.workspace.editor.RetainedDeclaration;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Owns one rename prompt and its confirmation on the event thread. The editor owns the accepted
/// write and its history, even if the prompt has since been retired.
final class ElementRenameWorkflow {
  static final String ACTION = "edit.rename-element";

  private final DemoSite site;
  private final LanguageServer lsp;
  private final ElementSelection selection;
  private final EditorPanel editor;
  private final BooleanSupplier reviewOpen;
  private final BooleanSupplier agentWriting;
  private final SessionOperations operations;
  private final Consumer<String> status;
  private @Nullable RenameDialog open;
  private boolean closed;
  private final @Nullable Consumer<DialogScaffold> display;

  ElementRenameWorkflow(
      DemoSite site,
      ElementSelection selection,
      EditorPanel editor,
      BooleanSupplier reviewOpen,
      BooleanSupplier agentWriting,
      SessionOperations operations,
      Consumer<String> status,
      @Nullable Consumer<DialogScaffold> display) {
    this.site = site;
    this.lsp = site.lsp();
    this.selection = selection;
    this.editor = editor;
    this.reviewOpen = reviewOpen;
    this.agentWriting = agentWriting;
    this.operations = operations;
    this.status = status;
    this.display = display;
  }

  @Nullable String unavailableReason() {
    if (closed) return "This site is closed.";
    if (site.isDemo()) return "Renaming elements requires a local site.";
    if (site.world().isPresent()) return editor.elementRenameUnavailableReason();
    if (selection.current() == null) return "Select an element in the design.";
    var problem = operationUnavailableReason();
    if (problem != null) return problem;
    var target = selectedDeclaration();
    if (target == null) return "Wait for the engine to check the selected element.";
    if (!site.designFiles().contains(target.file()))
      return "Select an element in an editable design file.";
    return null;
  }

  private @Nullable String operationUnavailableReason() {
    var problem = editor.elementRenameUnavailableReason();
    if (problem != null) return problem;
    if (agentWriting.getAsBoolean())
      return "Wait for the agent to finish before renaming an element.";
    if (reviewOpen.getAsBoolean()) return "Finish the open review before renaming an element.";
    return null;
  }

  private @Nullable RetainedDeclaration selectedDeclaration() {
    var name = selection.current();
    return name == null ? null : RetainedDeclaration.find(lsp, name, selection.file());
  }

  void open(Component parent, BooleanSupplier canNavigate, Runnable navigate) {
    if (closed) return;
    if (open != null) {
      if (open.dialog() != null) open.dialog().toFront();
      return;
    }
    var reason = unavailableReason();
    if (reason != null) {
      status.accept(reason);
      return;
    }
    var target = selectedDeclaration();
    if (target == null || !site.designFiles().contains(target.file())) return;
    var prompt = new RenameDialog(target, canNavigate, navigate);
    open = prompt;
    prompt.observe();
    try {
      if (display == null) prompt.showModal(parent, "Rename element");
      else display.accept(prompt);
    } catch (RuntimeException failure) {
      prompt.retire();
      throw failure;
    }
  }

  void close() {
    closed = true;
    if (open != null) open.dismiss();
  }

  private enum TargetStatus {
    CHECKING,
    CHANGED,
    CURRENT
  }

  private TargetStatus targetStatus(RetainedDeclaration target) {
    if (lsp.checkingDesign()) return TargetStatus.CHECKING;
    var current = currentDeclaration(target);
    return current != null
            && target.sameDeclarationSpan(current)
            && target.key().equals(current.key())
        ? TargetStatus.CURRENT
        : TargetStatus.CHANGED;
  }

  private @Nullable RetainedDeclaration currentDeclaration(RetainedDeclaration target) {
    return site.designFiles().contains(target.file())
        ? RetainedDeclaration.find(lsp, target.element().name(), target.file())
        : null;
  }

  private enum Phase {
    DRAFT,
    OPENING_FILE,
    CHECKING_FILE,
    WRITING
  }

  private record Confirmation(
      RetainedDeclaration target, String name, EditorElementRename.Source source) {}

  private final class RenameDialog extends DialogScaffold {
    // Only the check requested by opening this declaration can advance the draft's binding.
    private RetainedDeclaration target;
    private final BooleanSupplier canNavigate;
    private final JTextField field;
    private final Prose hint;
    private final StudioPanel diagnostics = new StudioPanel(new BorderLayout());
    private final CommandBlock convert = new CommandBlock("renameConvert");
    private final JButton rename;
    private final JButton go = Buttons.secondary("Go to element…");
    private Runnable unsubscribe = () -> {};
    private Phase phase = Phase.DRAFT;
    private @Nullable Confirmation confirmed;
    private @Nullable String refusal;

    RenameDialog(RetainedDeclaration target, BooleanSupplier canNavigate, Runnable navigate) {
      super(Width.COMPACT, Risk.ORDINARY);
      this.target = target;
      this.canNavigate = canNavigate;
      var name = target.element().name();
      field = new JTextField(name);
      field.setName("messageInput");
      field.selectAll();
      var form = FormLayout.form().field("New name", field, " ");
      // The one field is laid out with a hint.
      hint = requireNonNull(form.hintAt(0, 0));
      diagnostics.setOpaque(false);
      diagnostics.setVisible(false);
      form.full(diagnostics);
      // A conversion command is shown for the builder to run in the site folder.
      convert.setVisible(false);
      form.full(convert);
      heading("What should " + name + " be named?")
          .intro("Updates references and moves any saved solve files and files the element owns.")
          .body(form)
          .closeLabel("Cancel")
          .initialFocus(field);
      rename = primary("Rename");
      rename.setActionCommand(ACTION);
      rename.addActionListener(event -> confirm());
      go.setActionCommand("go.element");
      go.addActionListener(event -> {
        dismiss();
        SwingUtilities.invokeLater(() -> {
          if (!closed && canNavigate.getAsBoolean()) navigate.run();
        });
      });
      secondary(go);
      onDismiss(this::retire);
    }

    void observe() {
      unsubscribe = lsp.onChange(() -> SwingUtilities.invokeLater(this::languageChanged));
      refreshDraft();
    }

    void retire() {
      unsubscribe.run();
      confirmed = null;
      if (open == this) open = null;
    }

    @Override
    protected boolean canDismiss() {
      return closed || confirmed == null;
    }

    private void languageChanged() {
      if (open != this) return;
      if (phase == Phase.CHECKING_FILE) writeWhenChecked();
      else if (phase == Phase.DRAFT) refreshDraft();
    }

    private TargetStatus refreshDraft() {
      var state = targetStatus(target);
      rename.setEnabled(state == TargetStatus.CURRENT);
      go.setVisible(state == TargetStatus.CHANGED && canNavigate.getAsBoolean());
      hint.setText(
          switch (state) {
            case CHECKING -> "The engine is still checking the design.";
            case CHANGED -> target.element().name() + " changed or was removed.";
            case CURRENT -> refusal == null ? " " : refusal;
          });
      fit();
      return state;
    }

    private void confirm() {
      if (open != this || confirmed != null) return;
      var confirmation = captureConfirmation();
      if (confirmation == null || refreshDraft() != TargetStatus.CURRENT) return;
      var problem = operationUnavailableReason();
      if (problem != null) {
        refusal = problem;
        refreshDraft();
        return;
      }
      confirmed = confirmation;
      refusal = null;
      diagnostics.removeAll();
      diagnostics.setVisible(false);
      convert.setVisible(false);
      rename.setEnabled(false);
      field.setEditable(false);
      closeButton().setEnabled(false);
      if (declarationOpen(confirmation.target())) write(confirmation);
      else openDeclaration(confirmation);
    }

    private @Nullable Confirmation captureConfirmation() {
      try {
        return new Confirmation(
            target,
            field.getText(),
            EditorElementRename.Source.capture(lsp, site.root(), target.file()));
      } catch (IOException failure) {
        refusal = "Studio couldn’t verify " + target.file() + ". Reopen the file, then try again.";
        refreshDraft();
        return null;
      }
    }

    private boolean declarationOpen(RetainedDeclaration declaration) {
      var file = declaration.file();
      return editor.openTabs().stream().anyMatch(tab -> tab.editor.file().equals(file));
    }

    private void openDeclaration(Confirmation confirmation) {
      phase = Phase.OPENING_FILE;
      var declaration = confirmation.target();
      var element = declaration.element();
      var problem = ElementRename.nameProblem(element.name(), confirmation.name(), lsp.elements());
      if (problem != null) {
        finished(confirmation, new Refused(problem));
        return;
      }
      var location =
          new DiagnosticLocation(
              declaration.file(),
              element.first() + 1,
              element.firstCharacter() + 1,
              element.firstCharacter());
      editor.openDiagnostic(location, ignored -> {});
      // Navigation can be superseded without delivering a location result. After the read has
      // settled, the tab itself tells us whether the editor can accept the confirmed write.
      operations.whenIdle(() -> {
        if (!owns(confirmation)) return;
        phase = Phase.CHECKING_FILE;
        writeWhenChecked();
      });
    }

    private void writeWhenChecked() {
      // The file is checked only while a confirmation is held: retiring the dialog ends the check.
      var confirmation = requireNonNull(confirmed);
      var declaration = confirmation.target();
      var name = declaration.element().name();
      if (!declarationOpen(declaration)) {
        finished(
            confirmation,
            new Refused("Studio couldn’t open " + declaration.file() + " to rename " + name + "."));
        return;
      }
      if (lsp.checkingDesign()) {
        hint.setText("The engine is still checking the design.");
        fit();
        return;
      }
      // Opening the file adds an overlay to the binding and changes its key even with unchanged
      // source. Require the same source revision and declaration before using the new binding.
      var current = currentDeclaration(declaration);
      if (!confirmation.source().current(lsp)
          || current == null
          || !declaration.sameDeclarationSpan(current)
          || !sameSavedSource(confirmation)) {
        finished(confirmation, new Refused(name + " changed or was removed."));
        return;
      }
      target = current;
      var problem = operationUnavailableReason();
      if (problem == null) write(confirmation);
      else finished(confirmation, new Refused(problem));
    }

    private boolean sameSavedSource(Confirmation confirmation) {
      // A refused write returns to this draft, so even the draft must keep its original subject.
      try {
        confirmation.source().disk().verify();
        return true;
      } catch (IOException changed) {
        return false;
      }
    }

    private boolean owns(Confirmation confirmation) {
      return open == this && confirmed == confirmation;
    }

    private void write(Confirmation confirmation) {
      phase = Phase.WRITING;
      // The selection callback also serves undo and redo, whose lifetime belongs to the editor.
      editor.renameElement(
          target,
          confirmation.source(),
          confirmation.name(),
          selection::select,
          result -> finished(confirmation, result));
    }

    private void finished(Confirmation confirmation, @Nullable Refused result) {
      if (!owns(confirmation)) return;
      confirmed = null;
      phase = Phase.DRAFT;
      if (result == null) {
        dismiss();
        return;
      }
      refusal = result.message();
      field.setEditable(true);
      closeButton().setEnabled(true);
      if (result.command() != null) {
        convert.show(result.command());
        convert.setVisible(true);
      }
      if (result.details() != null) {
        diagnostics.add(ProblemDetails.disclosure("renameElementDetails", result.details()));
        diagnostics.setVisible(true);
      }
      refreshDraft();
      field.requestFocusInWindow();
    }
  }
}
