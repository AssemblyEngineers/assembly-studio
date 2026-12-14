package org.assemblyengine.studio.ui.kit;

import java.awt.Dimension;
import java.awt.Graphics;
import javax.swing.JComponent;
import javax.swing.Timer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;

/// A short indeterminate mark whose timer only runs while the strip is attached.
final class PendingStrip extends JComponent {
  private final Timer timer =
      new Timer(Math.max(1, Tokens.get().millis("motion-loop") / 30), e -> repaint());
  private boolean running;

  PendingStrip() {
    setVisible(false);
  }

  void setRunning(boolean running) {
    this.running = running;
    setVisible(running);
    if (running && isDisplayable()) timer.start();
    else timer.stop();
  }

  @Override
  public void addNotify() {
    super.addNotify();
    if (running) timer.start();
  }

  @Override
  public void removeNotify() {
    timer.stop();
    super.removeNotify();
  }

  @Override
  public Dimension getPreferredSize() {
    return new Dimension(0, StudioTheme.px("progress-compact-height"));
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    int width = getWidth() / 3;
    int travel = Math.max(1, getWidth() - width);
    int period = Tokens.get().millis("motion-loop");
    int x = (int) ((System.currentTimeMillis() % period) * travel / period);
    graphics.setColor(StudioTheme.color("accent"));
    graphics.fillRect(x, 0, width, getHeight());
  }
}
