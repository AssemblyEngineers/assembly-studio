package org.assemblyengine.studio.workspace.inspector;

import static org.assemblyengine.studio.workspace.inspector.DesignMessagePanel.replace;

import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.util.Objects;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Where the Inspector shows a design message, a state note and the selection strip.
///
/// A message goes to one of three slots: beside the selected address, under the element's facts, or
/// above the empty state when no element is shown. Exactly one slot holds a message at a time, and
/// extension repair sections hide while a finding message shows.
final class MessageSlots {
  private final JPanel stateLine = new StudioPanel();
  private final JLabel stateNote = Ui.small("", "text-secondary");
  private final JPanel selectionStrip = new StudioPanel(new BorderLayout());
  private final JPanel addressMessage = new StudioPanel(new BorderLayout());
  private final JPanel findingMessage = new StudioPanel(new BorderLayout());
  private final JPanel repairMessage = new StudioPanel();
  private final JPanel selectedRegion = new StudioPanel(new BorderLayout());
  private final JPanel emptyProblem = new StudioPanel(new BorderLayout());
  private @Nullable String stateNoteText;

  MessageSlots() {
    stateLine.setOpaque(false);
    stateLine.setName("inspectorStateLine");
    stateLine.setLayout(new BoxLayout(stateLine, BoxLayout.X_AXIS));
    selectionStrip.setOpaque(false);
    selectionStrip.setName("inspectorSelectionStrip");
    addressMessage.setOpaque(false);
    addressMessage.setVisible(false);
    addressMessage.setName("inspectorMessage");
    findingMessage.setOpaque(false);
    findingMessage.setVisible(false);
    findingMessage.setName("inspectorElementMessage");
    repairMessage.setOpaque(false);
    repairMessage.setVisible(false);
    repairMessage.setLayout(new BoxLayout(repairMessage, BoxLayout.Y_AXIS));
    selectedRegion.setName("inspectorSelectedRegion");
    selectedRegion.add(selectionStrip, BorderLayout.NORTH);
    selectedRegion.add(addressMessage, BorderLayout.CENTER);
    selectedRegion.setOpaque(true);
    selectedRegion.setVisible(false);
    StudioTheme.bg(selectedRegion, "surface-panel");
    stateNote.setName("inspectorStateNote");
    stateNote.setVisible(false);
    emptyProblem.setOpaque(false);
    emptyProblem.setVisible(false);
    emptyProblem.setName("inspectorEmptyMessage");
  }

  /// Adds the slots under an element's facts, one per row of `line`, in reading order.
  void mount(JPanel facts, GridBagConstraints line) {
    facts.add(stateLine, line);
    facts.add(stateNote, line);
    facts.add(selectedRegion, line);
    facts.add(findingMessage, line);
    facts.add(repairMessage, line);
  }

  /// The slot above the empty state, for a problem that belongs to no element.
  JComponent emptyProblem() {
    return emptyProblem;
  }

  /// The row that extension state sections share with the engine's state.
  JPanel stateLine() {
    return stateLine;
  }

  /// The slot for extension repair sections, which hide while a finding message shows.
  JPanel repairMessage() {
    return repairMessage;
  }

  boolean showsFinding() {
    return findingMessage.getComponentCount() != 0;
  }

  /// Shows `message` in its slot and clears the other two, or clears all three for null.
  ///
  /// @param inStrip whether the message belongs to the selected address
  /// @param empty whether no element is shown, so the empty state is what shows
  void show(@Nullable JComponent message, boolean inStrip, boolean empty) {
    if (message == null
        && addressMessage.getComponentCount() == 0
        && findingMessage.getComponentCount() == 0
        && emptyProblem.getComponentCount() == 0) return;
    // With no element selected the empty state is what shows, so a problem that belongs to no
    // element goes above it.
    var target = empty ? emptyProblem : inStrip ? addressMessage : findingMessage;
    if (message != null && message.getParent() == target) return;
    for (var other : new JPanel[] {addressMessage, findingMessage, emptyProblem})
      if (other != target) {
        replace(other, null);
        other.setVisible(false);
      }
    replace(target, message);
    target.setVisible(message != null);
    repairMessage.setVisible(
        findingMessage.getComponentCount() == 0 && repairMessage.getComponentCount() != 0);
    updateSelectedRegion();
  }

  /// Whether the message is still mounted, as it is not after the selection moved.
  boolean holds(JComponent message) {
    var parent = message.getParent();
    return parent == addressMessage || parent == findingMessage || parent == emptyProblem;
  }

  /// A quiet sentence under the state line for an outcome that needs no change; null clears it.
  void stateNote(@Nullable String text) {
    if (Objects.equals(text, stateNoteText)) return;
    stateNoteText = text;
    stateNote.setText(text == null ? "" : Html.literal(text));
    stateNote.getAccessibleContext().setAccessibleName(text == null ? "" : text);
    stateNote.setVisible(text != null);
    stateNote.revalidate();
  }

  /// Shows a form's selection strip above the address message, or removes it for null.
  void mountSelectionStrip(@Nullable JComponent strip) {
    selectionStrip.setVisible(strip != null);
    replace(selectionStrip, strip);
    updateSelectedRegion();
  }

  private void updateSelectedRegion() {
    boolean showStrip = selectionStrip.isVisible();
    boolean showMessage = addressMessage.isVisible();
    selectedRegion.setVisible(showStrip || showMessage);
    if (!showStrip && !showMessage) {
      selectedRegion.setBorder(BorderFactory.createEmptyBorder());
      return;
    }
    String accent =
        showStrip && selectionStrip.getComponentCount() > 0
            ? (String)
                ((JComponent) selectionStrip.getComponent(0)).getClientProperty("selectionAccent")
            : null;
    int pad = StudioTheme.px("space-8");
    var padding = Ui.pad(pad, pad, pad, pad);
    selectedRegion.setBorder(
        accent == null
            ? padding
            : BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(
                    0, StudioTheme.px("stroke-focus"), 0, 0, StudioTheme.color(accent)),
                padding));
  }
}
