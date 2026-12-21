package org.assemblyengine.studio.ui;

import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.nio.file.Path;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.TransferHandler;
import org.assemblyengine.studio.theme.StudioTheme;

/// A local path on one line, in the mono face, written as [DisplayPath] writes it.
///
/// A path too wide for the line loses characters from its middle and keeps its last folder name
/// whole. The full absolute path is the tooltip and the accessible description, and Copy always
/// copies the full path, whatever part is selected, because a shortened path names no real folder.
/// The text can take focus, so the path is reachable from the keyboard.
public final class PathText extends JTextField {
  private final Path path;
  private final String display;

  private PathText(Path path, String display, String token) {
    super(display);
    this.path = path;
    this.display = display;
    setEditable(false);
    setOpaque(false);
    setBorder(null);
    setFont(StudioTheme.font("code-small"));
    StudioTheme.fg(this, token);
    setToolTipText(path.toString());
    getAccessibleContext().setAccessibleDescription(path.toString());
    setTransferHandler(new FullPathTransfer(path.toString()));
  }

  /// `path` with the home folder of the account Studio runs as written as `~`.
  public static PathText of(Path path, String token) {
    return new PathText(path, DisplayPath.of(path), token);
  }

  /// The path this text stands for, as given.
  public Path path() {
    return path;
  }

  /// The text before it was shortened to fit, such as `~/sites/harbor`.
  public String displayText() {
    return display;
  }

  @Override
  public void updateUI() {
    super.updateUI();
    // The look puts a field's outline back on a theme change. This is read-only text in a form,
    // not an input, so it has none, and with no outline FlatLaf leaves the transparent field
    // unfilled.
    setBorder(null);
  }

  @Override
  public void setBounds(int x, int y, int width, int height) {
    super.setBounds(x, y, width, height);
    var insets = getInsets();
    var metrics = getFontMetrics(getFont());
    var fitted =
        DisplayPath.elideMiddle(display, metrics::stringWidth, width - insets.left - insets.right);
    if (!fitted.equals(getText())) {
      super.setText(fitted);
      // A field scrolled to its caret would hide the start of a path that just fit.
      setCaretPosition(0);
    }
  }

  /// Copies the full path rather than the selected part of the shortened one.
  private static final class FullPathTransfer extends TransferHandler {
    private final String full;

    FullPathTransfer(String full) {
      this.full = full;
    }

    @Override
    public int getSourceActions(JComponent component) {
      return COPY;
    }

    @Override
    protected Transferable createTransferable(JComponent component) {
      return new StringSelection(full);
    }
  }
}
