package org.assemblyengine.studio.workspace.review;

import java.awt.BorderLayout;
import java.util.List;
import javax.swing.JButton;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// What holds a review open: each kit its checkpoint holds that the site lacks, why, what to do,
/// and the command that closes the review whatever stands in the way. It is part of the review, so
/// that it is still there after the status bar has moved on, and it leaves only when no kit is
/// held.
final class HeldKits extends StudioPanel {
  private final JButton save;
  private List<Object> shown = List.of();

  /// @param save the button of [ProposalController#SAVE_COPIES], which this keeps through changes
  HeldKits(JButton save) {
    super(new BorderLayout());
    this.save = save;
    setOpaque(false);
    setVisible(false);
  }

  /// @param held the kits that hold the review, or none
  /// @param undo the name of the command that puts files back in this review
  /// @param reopen the name of the command that brings the review back after copies closed it
  void show(List<LeftAlone> held, String undo, String reopen) {
    setVisible(!held.isEmpty());
    var next = List.<Object>of(held, undo, reopen);
    if (next.equals(shown)) return;
    shown = next;
    // Taking the button out moves the focus on, so a focused button asks for it back.
    boolean focused = save.isFocusOwner();
    removeAll();
    if (!held.isEmpty()) add(banner(held, undo, reopen));
    revalidate();
    repaint();
    if (focused && !held.isEmpty()) save.requestFocusInWindow();
  }

  private Banner banner(List<LeftAlone> held, String undo, String reopen) {
    // One column, with no stack inside it: a paragraph a level down is measured before it has its
    // width, and loses the lines it wraps to.
    var rows = Ui.stack(StudioTheme.px("space-2"));
    for (var kit : held) {
      var path = Prose.small(kit.path(), "text-primary");
      if (rows.getComponentCount() > 0) path.setBorder(Ui.pad(StudioTheme.px("space-8"), 0, 0, 0));
      rows.add(path);
      rows.add(Prose.small(kit.advice(undo), "text-secondary"));
    }
    var them = held.size() == 1 ? "this kit" : "these kits";
    var after =
        Prose.small(
            "Save copies and close saves "
                + (held.size() == 1 ? "a copy of " : "copies of ")
                + them
                + " in saved-kits/ in the site folder, then keeps your files as they are and closes"
                + " this review. To bring it back, choose "
                + reopen
                + ".",
            "text-secondary");
    after.setBorder(Ui.pad(StudioTheme.px("space-8"), 0, 0, 0));
    rows.add(after);
    var count = held.size() == 1 ? "1 kit." : held.size() + " kits.";
    return new Banner(
        Banner.Kind.WARN, "Held open.", "Studio can’t put back " + count, null, rows, save);
  }
}
