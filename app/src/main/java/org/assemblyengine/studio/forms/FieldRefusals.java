package org.assemblyengine.studio.forms;

import static org.assemblyengine.studio.forms.MemberInputs.suffix;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The refusal rows of one form's current tree, and the one row of save feedback.
///
/// A refusal belongs to one spelling of one field, even when it shares a row with other fields. The
/// save feedback sits directly above the saving setting's refusal, so it stays beside that setting
/// when the form lays its rows out again.
final class FieldRefusals {
  /// A refusal's text, kept so a rebuilt field with the same spelling shows it again.
  record RejectedText(String message, @Nullable Span bounds, boolean submission) {}

  private static final class Refusal {
    final JPanel row;
    final Prose text;
    private @Nullable JTextField source;
    private @Nullable String spelling;
    private boolean submission;

    Refusal(JPanel row, Prose text) {
      this.row = row;
      this.text = text;
    }

    void show(@Nullable String message) {
      show(message, null, false);
    }

    void show(@Nullable String message, @Nullable JTextField source, boolean submission) {
      this.source = message == null ? null : source;
      spelling = this.source == null ? null : this.source.getText();
      this.submission = submission;
      text.setText(message);
      text.setToolTipText(message);
      text.getAccessibleContext().setAccessibleName(message);
      text.setVisible(message != null);
      row.setVisible(message != null);
    }

    @Nullable RejectedText forField(JTextField field, @Nullable Span bounds) {
      // A refusal can share a row with other fields, but it belongs to one spelling.
      return field == source && field.getText().equals(spelling)
          ? new RejectedText(text.getText(), bounds, submission)
          : null;
    }
  }

  private final Consumer<String> actions;
  private final Function<ShapeId, @Nullable JComponent> addressTarget;
  private final Map<ShapeId, Refusal> errors = new LinkedHashMap<>();
  private @Nullable Prose saveStatus;
  private @Nullable JPanel saveRow;
  private @Nullable JButton cancelSave;
  private @Nullable String savingMember;

  /// @param addressTarget the current tree's control at an exact address, or null
  FieldRefusals(Consumer<String> actions, Function<ShapeId, @Nullable JComponent> addressTarget) {
    this.actions = actions;
    this.addressTarget = addressTarget;
  }

  /// Forgets the refusal rows of the tree being replaced.
  void clear() {
    errors.clear();
  }

  boolean has(ShapeId address) {
    return errors.containsKey(address);
  }

  /// A refusal sits directly under the row of the field it refuses, so it never reads as the next
  /// row's.
  JComponent row(ShapeId address, boolean indent) {
    var text = Prose.small("", "danger-text");
    text.setName(
        "refusal-"
            + (address.row() < 0 && address.field() == null ? address.member() : suffix(address)));
    text.setFocusable(false);
    var icon = new JLabel(Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
    icon.setVerticalAlignment(SwingConstants.TOP);
    var row = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    row.setOpaque(false);
    row.add(icon, BorderLayout.LINE_START);
    row.add(text, BorderLayout.CENTER);
    if (indent) row.setBorder(Ui.pad(0, StudioTheme.px("space-24"), 0, 0));
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    var refusal = new Refusal(row, text);
    refusal.show(null);
    errors.put(address, refusal);
    return row;
  }

  /// The message showing in the refusal row built for exactly this address, or null.
  @Nullable String shownAt(ShapeId address) {
    var refusal = errors.get(address);
    return refusal == null || !refusal.row.isVisible() ? null : refusal.text.getText();
  }

  /// Shows a message in the refusal row built for exactly this address.
  void showAt(ShapeId address, String message) {
    // Callers build the row for this address first.
    Objects.requireNonNull(errors.get(address)).show(message);
  }

  /// Shows a field's own refusal, tied to the text of the field at that address if there is one.
  void show(ShapeId address, @Nullable String message) {
    var error = refusalFor(address);
    if (error != null)
      error.show(
          message, addressTarget.apply(address) instanceof JTextField field ? field : null, false);
  }

  /// Shows the host's answer to a submitted spelling.
  void showSubmission(ShapeId address, String message, @Nullable JTextField field) {
    var refusal = refusalFor(address);
    if (refusal != null) refusal.show(message, field, true);
  }

  /// Shows a refusal again on a rebuilt field.
  void restore(ShapeId address, JTextField field, RejectedText saved) {
    var refusal = refusalFor(address);
    if (refusal != null) refusal.show(saved.message(), field, saved.submission());
  }

  void clear(ShapeId address) {
    show(address, null);
    show(new ShapeId(address.member(), -1, null), null);
  }

  /// The refusal showing for this field's current spelling, or null.
  @Nullable RejectedText rejected(ShapeId address, JTextField field, @Nullable Span bounds) {
    var error = refusalFor(address);
    return error == null ? null : error.forField(field, bounds);
  }

  /// The refusal row under the address's own field, or the setting's own when that field is not
  /// shown.
  private @Nullable Refusal refusalFor(ShapeId address) {
    var exact = errors.get(address);
    return exact != null ? exact : errors.get(new ShapeId(address.member(), -1, null));
  }

  /// @param member the saving setting, or null once the form is disposed
  /// @param changeAddress the address of the write in flight, or null
  void progress(
      @Nullable String member, EditSaveProgress progress, @Nullable ShapeId changeAddress) {
    String message = progress.message();
    savingMember = message == null ? null : member;
    if (saveStatus == null) {
      if (savingMember == null) return;
      saveStatus = Prose.small("", "text-secondary");
      saveStatus.setName("inspectorSavingEdit");
      saveStatus.setFocusable(false);
      cancelSave = Buttons.link("Cancel", Buttons.Height.COMPACT);
      cancelSave.setName("inspectorCancelSave");
      cancelSave.setActionCommand("design.cancel-save");
      cancelSave.putClientProperty("studio.actionId", "design.cancel-save");
      cancelSave.addActionListener(event -> actions.accept("design.cancel-save"));
      saveRow = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
      saveRow.setOpaque(false);
      saveRow.setAlignmentX(Component.LEFT_ALIGNMENT);
      saveRow.add(saveStatus, BorderLayout.CENTER);
      saveRow.add(cancelSave, BorderLayout.LINE_END);
    }
    saveStatus.setText(message);
    saveStatus.getAccessibleContext().setAccessibleName(message);
    // Built with saveStatus.
    Objects.requireNonNull(cancelSave).setVisible(progress.showCancel() && savingMember != null);
    mount(changeAddress);
  }

  /// Puts the save feedback back above its refusal after the rows were built again.
  void remount(Function<String, @Nullable ShapeId> changeAddress) {
    if (savingMember != null) mount(changeAddress.apply(savingMember));
  }

  private void mount(@Nullable ShapeId changeAddress) {
    var refusal =
        savingMember == null
            ? null
            : changeAddress != null && changeAddress.member().equals(savingMember)
                ? refusalFor(changeAddress)
                : errors.get(new ShapeId(savingMember, -1, null));
    var row = refusal == null ? null : refusal.row;
    var target = row == null ? null : row.getParent();
    // Only a named saving member mounts, and progress() built the row when it named one.
    var saveRow = Objects.requireNonNull(this.saveRow);
    var previous = saveRow.getParent();
    if (previous == target
        && (target == null
            || target.getComponentZOrder(saveRow) == target.getComponentZOrder(row) - 1)) return;
    if (previous != null) {
      previous.remove(saveRow);
      previous.revalidate();
      previous.repaint();
    }
    if (target != null) {
      target.add(saveRow, target.getComponentZOrder(row));
      target.revalidate();
      target.repaint();
    }
  }
}
