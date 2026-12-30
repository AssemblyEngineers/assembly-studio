package org.assemblyengine.studio.workspace.editor;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.nio.file.Path;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// What a file tab shows: the file's label, its badges and a close mark.
///
/// Every child is decorative and takes no mouse input. A child tooltip registers mouse listeners
/// that intercept presses before the tabbed pane sees them, so [FileTabs] owns every press, hover
/// and tooltip and asks this title only where its parts are and which state to draw.
public final class TabTitle extends StudioPanel {
  private static final int GAP = StudioTheme.px("space-6");

  /// How the close mark is drawn. Only [FileTabs] knows where the pointer is.
  enum CloseState {
    IDLE,
    HOT,
    PRESSED
  }

  private final Dot dot = new Dot();
  private final JLabel error =
      new JLabel(Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
  private final JComponent saving;
  private final String savingText;
  private final Component savingGap = Box.createHorizontalStrut(GAP);
  private final CloseMark close = new CloseMark();
  private final JLabel name;
  private @Nullable String description;
  private boolean selected;
  private boolean hovered;

  TabTitle(Path file) {
    savingText = file.toString().endsWith(".aekit") ? "Saving kit" : "Saving design file";
    saving = Progress.spinner(savingText);
    setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
    setOpaque(false);
    getAccessibleContext().setAccessibleName(file.toString());
    name = new JLabel(file.getFileName().toString());
    name.setName("tabTitleName");
    StudioTheme.fg(name, "text-secondary");
    add(name);
    add(Box.createHorizontalStrut(GAP));
    error.setName("tabErrorMark");
    error.getAccessibleContext().setAccessibleName("Has errors");
    add(error);
    dot.setName("unsavedDesignFile");
    add(dot);
    saving.setName("savingDesignFile");
    add(savingGap);
    add(saving);
    add(Box.createHorizontalStrut(GAP));
    close.setName("closeDesignFile");
    close.getAccessibleContext().setAccessibleName("Close " + file.getFileName());
    add(close);
    saving(false);
  }

  void label(String label) {
    if (!label.equals(name.getText())) {
      name.setText(label);
      revalidate();
    }
  }

  public void mark(boolean unsaved, boolean hasErrors) {
    dot.setVisible(unsaved);
    error.setVisible(hasErrors);
    description =
        unsaved
            ? (hasErrors ? "Unsaved, has errors" : "Unsaved")
            : (hasErrors ? "Has errors" : null);
    describe();
  }

  void saving(boolean active) {
    savingGap.setVisible(active);
    saving.setVisible(active);
    describe();
  }

  /// Whether this is the open file. Its name takes primary ink and its close mark stays shown.
  void selected(boolean open) {
    if (selected == open) return;
    selected = open;
    StudioTheme.fg(name, open ? "text-primary" : "text-secondary");
    close.repaint();
  }

  /// Whether the pointer is over this tab, which shows its close mark.
  void hovered(boolean over) {
    if (hovered == over) return;
    hovered = over;
    close.repaint();
  }

  /// The close mark keeps its room on every tab so no tab changes width, but it is drawn only on
  /// the open file and the one under the pointer. The row then reads as names. Close file and a
  /// middle click still close any tab.
  private boolean closeShown() {
    return selected || hovered;
  }

  void closeState(CloseState state) {
    close.state = state;
    close.repaint();
  }

  /// The close mark's bounds in this title's coordinates.
  public Rectangle closeBounds() {
    return close.getBounds();
  }

  /// Publishes the status on the tab's accessible page, which Swing exposes in place of this custom
  /// header. Call again after the title is attached to a different tab index.
  void describe() {
    var status = saving.isVisible() ? savingText : description;
    getAccessibleContext().setAccessibleDescription(status);
    var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, this);
    if (tabs == null) return;
    int index = tabs.indexOfTabComponent(this);
    if (index >= 0) {
      tabs.getAccessibleContext()
          .getAccessibleChild(index)
          .getAccessibleContext()
          .setAccessibleDescription(status);
    }
  }

  /// The mark at the end of every tab, sized in all three states so a tab never changes width.
  private final class CloseMark extends JComponent {
    private static final int SIZE = StudioTheme.px("icon-md");

    CloseState state = CloseState.IDLE;
    private final Icon idle = Icons.get("close", StudioTheme.px("icon-sm"), "text-secondary");
    private final Icon engaged = Icons.get("close", StudioTheme.px("icon-sm"), "text-primary");

    CloseMark() {
      var size = new Dimension(SIZE, SIZE);
      setPreferredSize(size);
      setMaximumSize(size);
      setAlignmentY(0.5f);
    }

    @Override
    public AccessibleContext getAccessibleContext() {
      if (accessibleContext == null) {
        accessibleContext =
            new AccessibleJComponent() {
              @Override
              public AccessibleRole getAccessibleRole() {
                return AccessibleRole.PUSH_BUTTON;
              }
            };
      }
      return accessibleContext;
    }

    @Override
    protected void paintComponent(Graphics g) {
      var g2 = (Graphics2D) g.create();
      try {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (state != CloseState.IDLE) {
          g2.setColor(
              StudioTheme.color(state == CloseState.PRESSED ? "surface-pressed" : "surface-hover"));
          int arc = StudioTheme.px("radius-sm") * 2;
          g2.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
        }
        if (state == CloseState.IDLE && !closeShown()) return;
        var icon = state == CloseState.IDLE ? idle : engaged;
        icon.paintIcon(
            this,
            g2,
            (getWidth() - icon.getIconWidth()) / 2,
            (getHeight() - icon.getIconHeight()) / 2);
      } finally {
        g2.dispose();
      }
    }
  }

  private static final class Dot extends JComponent {
    private static final int DIAMETER = StudioTheme.px("space-6");

    Dot() {
      var size = new Dimension(DIAMETER, DIAMETER);
      setPreferredSize(size);
      setMaximumSize(size);
      setAlignmentY(0.5f);
    }

    @Override
    protected void paintComponent(Graphics g) {
      ((Graphics2D) g)
          .setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setColor(StudioTheme.color("text-primary"));
      g.fillOval(0, 0, DIAMETER, DIAMETER);
    }
  }
}
