package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.OptionalLong;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

final class OpeningPreview extends StudioPanel {
  private final JLabel title = Ui.heading("");
  private final JLabel designLabel = Ui.small("Drawing design", "text-primary");
  private final javax.swing.Icon designIcon =
      Icons.get("layer-plan", StudioTheme.px("icon-sm"), "text-secondary");
  private final JLabel waiting = Ui.small("Waiting", "text-secondary");
  private final JLabel tileCount = Ui.small("", "text-primary");
  private final Progress world = Progress.bar("Loading world");
  private final Progress design = Progress.bar("Drawing design");
  private final JComponent drawingSpinner = Progress.spinner("Drawing design");
  private final JPanel loadingStage;

  OpeningPreview() {
    super(new GridBagLayout());
    StudioTheme.bg(this, "surface-canvas");
    int gap = StudioTheme.px("space-6");
    tileCount.setFont(StudioTheme.font("numeric"));
    var load = new StudioPanel(new BorderLayout(gap, 0));
    load.setOpaque(false);
    load.add(
        Ui.row(gap, Progress.spinner("Loading world"), Ui.title("Loading world")),
        BorderLayout.CENTER);
    load.add(tileCount, BorderLayout.EAST);
    loadingStage = Ui.column(gap, load, world);
    var drawing = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
    drawing.setOpaque(false);
    drawing.add(Ui.row(gap, drawingSpinner, designLabel), BorderLayout.CENTER);
    drawing.add(waiting, BorderLayout.EAST);
    var stages =
        Ui.column(
            gap,
            title,
            Ui.small("The preview appears as tiles arrive.", "text-secondary"),
            loadingStage,
            drawing,
            design);
    int inset = StudioTheme.px("space-32");
    var cell = new GridBagConstraints();
    cell.fill = GridBagConstraints.HORIZONTAL;
    cell.weightx = 1;
    cell.insets = new Insets(0, inset, 0, inset);
    add(stages, cell);
    setVisible(false);
  }

  void setStage(String site, boolean drawing, int completed, int total) {
    title.setText("Opening " + site);
    waiting.setVisible(!drawing);
    designLabel.setIcon(drawing ? null : designIcon);
    drawingSpinner.setVisible(drawing);
    design.setVisible(drawing);
    loadingStage.setVisible(!drawing);
    if (!drawing) {
      tileCount.setText(total > 0 ? completed + " of " + total + " tiles" : "");
      world.setCount(
          completed, total > 0 ? OptionalLong.of(total) : OptionalLong.empty(), "tiles", false);
    }
  }
}
