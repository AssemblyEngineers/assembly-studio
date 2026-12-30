package org.assemblyengine.studio.workspace.inspector;

import static org.assemblyengine.studio.workspace.inspector.DesignMessagePanel.replace;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.util.ArrayList;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.lsp.TakenText;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.jspecify.annotations.Nullable;

/// The header line of the shown element: its name, its kind and source, the form's setting action,
/// and the facts behind the name's tooltip.
///
/// The action slot keeps the height of the last action while the next form loads, so the settings
/// below do not move up and back.
final class ElementFacts {
  private final LanguageServer lsp;
  private final SchematicView view;
  private final JLabel name = Ui.label("", "text-primary");
  private final JLabel what = Ui.small("", "text-secondary");
  // A paragraph, so a sentence with several takers wraps in a narrow Inspector instead of being
  // cut.
  private final Prose takenNote = Prose.small("", "text-secondary");
  private final JPanel settingAction = new StudioPanel(new BorderLayout());
  private final JComponent header;
  private @Nullable Diagnostic firstFinding;

  /// The height the header keeps for Add setting between two forms, or zero while one is shown.
  private int loadingActionHeight;

  /// @param view the schematic whose current slice the visible cell count refers to
  ElementFacts(LanguageServer lsp, SchematicView view) {
    this.lsp = lsp;
    this.view = view;
    header = headerFacts();
    name.setName("inspectorElementName");
    name.setFont(StudioTheme.font("code").deriveFont(Font.BOLD));
    what.setName("inspectorElementSource");
    takenNote.setName("inspectorTakenCells");
    takenNote.setVisible(false);
  }

  JComponent component() {
    return header;
  }

  /// The line under the header that says which later elements took this element's cells. It has no
  /// text and is hidden while the element lost none.
  JComponent takenNote() {
    return takenNote;
  }

  /// The most severe finding on the element shown, or null.
  @Nullable Diagnostic firstFinding() {
    return firstFinding;
  }

  /// Forgets the finding, before the facts are read again.
  void forgetFinding() {
    firstFinding = null;
  }

  /// Shows `element`'s name, kind and source, then its placement.
  void show(Element element) {
    name.setText(Html.literal(element.name()));
    name.getAccessibleContext().setAccessibleName(element.name());
    String sourceText = element.kind() + " · " + fileAndLine(element);
    what.setText(Html.literal(sourceText));
    what.setToolTipText(Html.literal(whatText(element)));
    what.getAccessibleContext().setAccessibleName(whatText(element));
    showPlacement(element);
  }

  /// Puts the form's setting action in the header, or empties it for null.
  void action(JButton button) {
    replace(settingAction, button);
  }

  /// Empties the action slot but keeps its height until the next form's action arrives.
  void holdActionSlot() {
    loadingActionHeight = Math.max(loadingActionHeight, settingAction.getPreferredSize().height);
    replace(settingAction, null);
  }

  /// Lets the action slot take the height of what it holds, once a form is shown.
  void releaseActionSlot() {
    loadingActionHeight = 0;
  }

  /// Reads the element's findings, extent and cell counts into the name's tooltip.
  void showPlacement(Element element) {
    showTaken(element);
    boolean blocked = false;
    for (var diagnostic : lsp.diagnostics()) {
      if (SolveStanding.of(diagnostic).needed()) continue;
      if ((diagnostic.file().equals(element.path())
              && diagnostic.line() >= element.first()
              && diagnostic.line() <= element.last())
          || PreviewData.isConflictOn(diagnostic, element.name())) {
        if (firstFinding == null || (!firstFinding.error() && diagnostic.error())) {
          firstFinding = diagnostic;
        }
        blocked |= diagnostic.error();
      }
    }
    String extent = !blocked && element.box() != null ? boxText(element.box()) : "";
    var totals =
        blocked
            ? ""
            : lsp.elementCells(element.name()).map(cells -> countsText(element, cells)).orElse("");
    var tooltip = new ArrayList<String>(4);
    tooltip.add(element.name());
    tooltip.add(whatText(element));
    if (!extent.isEmpty()) tooltip.add(extent);
    if (!totals.isEmpty()) tooltip.add(totals);
    name.setToolTipText(
        "<html>" + String.join("<br>", tooltip.stream().map(Html::escape).toList()) + "</html>");
    name.getAccessibleContext()
        .setAccessibleDescription(String.join(". ", tooltip.subList(1, tooltip.size())));
  }

  private void showTaken(Element element) {
    var sentence = TakenText.sentence(element);
    takenNote.setText(sentence);
    takenNote.setToolTipText(sentence.isEmpty() ? null : sentence);
    takenNote.setVisible(!sentence.isEmpty());
  }

  private String whatText(Element el) {
    var component =
        lsp.components().stream()
            .filter(c -> c.id().equals(el.component()))
            .map(c -> c.id() + " " + c.version())
            .findFirst()
            .orElse(el.component());
    return el.kind() + " · " + component + " · " + fileAndLine(el);
  }

  private static String fileAndLine(Element el) {
    return DesignNames.fileName(el.path()) + ":" + (el.first() + 1);
  }

  private static String boxText(Box b) {
    if (b == null) return "";

    return "X " + b.minX() + ".." + b.maxX() + "  Y " + b.minY() + ".." + b.maxY() + "  Z "
        + b.minZ() + ".." + b.maxZ();
  }

  /// Cells a later element took are not this element's to write, clear or adopt.
  private static long kept(LanguageServer.Run run) {
    return run.takenBy() == null ? run.length() : 0;
  }

  private String countsText(Element element, ElementCells cells) {
    long writes = 0, clears = 0, adopts = 0;
    for (var run : cells.runs()) {
      switch (run.role()) {
        case "write" -> writes += kept(run);
        case "clear" -> clears += kept(run);
        case "adopt" -> adopts += kept(run);
        default -> {}
      }
    }
    if (writes == 0 && clears == 0 && adopts == 0) return "";
    long inSection = 0;
    for (var mark : view.visible()) {
      // Taken cells are not counted in the totals, so they are not counted as visible either.
      if (mark.element().equals(element.name())
          && mark.role() != Role.CONFLICT
          && mark.role() != Role.TAKEN) inSection += mark.run().length();
    }
    var totals =
        new StringBuilder("Writes ")
            .append(writes)
            .append(writes == 1 ? " cell, clears " : " cells, clears ")
            .append(clears)
            .append(clears == 1 ? " cell, adopts " : " cells, adopts ")
            .append(adopts)
            .append(adopts == 1 ? " cell." : " cells.");
    if (inSection > 0)
      totals
          .append(' ')
          .append(inSection)
          .append(inSection == 1 ? " visible cell" : " visible cells")
          .append(" in this section.");
    return totals.toString();
  }

  private JComponent headerFacts() {
    settingAction.setOpaque(false);
    var facts =
        new StudioPanel(null) {
          @Override
          public Dimension getPreferredSize() {
            int height = Math.max(name.getPreferredSize().height, what.getPreferredSize().height);
            // The button leaves while the next element loads. Holding its height until then keeps
            // the settings below from moving up and back.
            int action = Math.max(settingAction.getPreferredSize().height, loadingActionHeight);
            return new Dimension(StudioTheme.px("space-8"), Math.max(height, action));
          }

          @Override
          public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
          }

          @Override
          public void doLayout() {
            var action = settingAction.getPreferredSize();
            int gap = StudioTheme.px("space-8");
            int width = getWidth();
            int height = getHeight();
            int titleWidth = Math.min(width, name.getPreferredSize().width);
            int actionWidth = Math.min(action.width, Math.max(0, width - titleWidth - gap));
            name.setBounds(0, 0, titleWidth, height);
            settingAction.setBounds(
                width - actionWidth, (height - action.height) / 2, actionWidth, action.height);
            int x = titleWidth + gap;
            int end = width - (actionWidth > 0 ? actionWidth + gap : 0);
            what.setBounds(x, 0, Math.max(0, end - x), height);
          }
        };
    facts.setOpaque(false);
    facts.add(name);
    facts.add(what);
    facts.add(settingAction);
    return facts;
  }
}
