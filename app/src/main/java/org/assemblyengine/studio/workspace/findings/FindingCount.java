package org.assemblyengine.studio.workspace.findings;

import javax.swing.JLabel;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

public final class FindingCount {
  private FindingCount() {}

  static String words(int count, String severity) {
    String noun = severity.equals("unspecified") ? "finding" : severity;
    if (noun.equals("needs solve")) return DesignState.solveWords(count);
    if (noun.equals("info")) noun = "note";
    return count + " " + noun + (count == 1 ? "" : "s");
  }

  public static @Nullable JLabel item(LanguageServer lsp, @Nullable Runnable open) {
    if (lsp.state() != LanguageServer.State.READY && lsp.state() != LanguageServer.State.PAUSED)
      return null;
    var facts = DesignState.withKitErrors(DesignState.site(lsp, false), lsp.diagnostics());
    String text = new DesignState(facts).status().orElse(null);
    if (text == null) return null;
    int errors = facts.errors(), warnings = facts.warnings();
    String token = errors > 0 ? "danger-text" : warnings > 0 ? "warning-text" : "text-secondary";
    var label = Ui.small(text, token);
    String icon = errors > 0 ? "error" : warnings > 0 ? "warning" : "solve";
    label.setIcon(Icons.get(icon, StudioTheme.px("icon-sm"), token));
    label.setName("findingCounts");
    label.setToolTipText(errors + warnings > 0 ? "All findings" : "Elements to solve");
    if (open != null) {
      label.setFocusable(true);
      label.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
      // Pressing, not clicking: an open popover closes on this same press and leaves the anchor
      // quiet until release, so the press that closes it cannot also open it again.
      label.addMouseListener(
          new java.awt.event.MouseAdapter() {
            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
              if (javax.swing.SwingUtilities.isLeftMouseButton(e)) open.run();
            }
          });
      label.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("ENTER"), "view.findings");
      label
          .getActionMap()
          .put(
              "view.findings",
              new javax.swing.AbstractAction() {
                public void actionPerformed(java.awt.event.ActionEvent e) {
                  open.run();
                }
              });
    }
    return label;
  }
}
