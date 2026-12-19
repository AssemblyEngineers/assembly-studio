package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Insets;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Floating bottom bar shown over the canvas while placing a point or box annotation.
final class AnnotationBar extends StudioPanel {
  private final JButton pointButton = Buttons.secondary("Point", Buttons.Height.COMPACT);
  private final JButton boxButton = Buttons.secondary("Box", Buttons.Height.COMPACT);
  private final JLabel guidance = Ui.small("", "text-secondary");
  private final JButton coordinates = Buttons.quiet("Coordinates…", Buttons.Height.COMPACT);
  private final JButton cancel = Buttons.quiet("Cancel", Buttons.Height.COMPACT);

  AnnotationBar(
      Consumer<Boolean> chooseBoxMode, Runnable openCoordinates, Runnable cancelAnnotating) {
    super(new BorderLayout(StudioTheme.px("space-8"), 0));
    setName("annotationCanvasBar");
    StudioTheme.bg(this, "surface-panel");
    int x = StudioTheme.px("space-12");
    int y = StudioTheme.px("space-6");
    setBorder(
        BorderFactory.createCompoundBorder(
            Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0), Ui.pad(y, x, y, x)));

    configureModeButton(pointButton, "annotationModePoint", "annotation", "Place a point note (P)");
    configureModeButton(boxButton, "annotationModeBox", "area", "Draw a box note (B)");
    pointButton.addActionListener(event -> chooseBoxMode.accept(false));
    boxButton.addActionListener(event -> chooseBoxMode.accept(true));

    coordinates.setName("annotationBarCoordinates");
    coordinates.setToolTipText("Enter exact coordinates in a form");
    coordinates.addActionListener(event -> openCoordinates.run());

    cancel.setName("annotationBarCancel");
    cancel.setToolTipText("Cancel annotating (Esc)");
    cancel.addActionListener(event -> cancelAnnotating.run());

    guidance.setName("annotationBarGuidance");

    var left =
        Ui.row(
            StudioTheme.px("space-4"),
            pointButton,
            boxButton,
            Ui.small("·", "text-muted"),
            guidance);
    var right = Ui.row(StudioTheme.px("space-4"), coordinates, cancel);
    add(left, BorderLayout.CENTER);
    add(right, BorderLayout.LINE_END);
    FocusReturn.install(this);
    setVisible(false);
  }

  private static void configureModeButton(
      JButton button, String name, String icon, String tooltip) {
    button.setName(name);
    button.setIcon(Icons.get(icon, StudioTheme.px("icon-sm"), "text-secondary"));
    button.setIconTextGap(StudioTheme.px("space-4"));
    int pad = StudioTheme.px("space-6");
    button.setMargin(new Insets(0, pad, 0, pad));
    button.setToolTipText(tooltip);
  }

  void showState(boolean boxMode, String text, boolean showCoordinates) {
    pointButton.setSelected(!boxMode);
    boxButton.setSelected(boxMode);
    pointButton.setIcon(
        Icons.get(
            "annotation", StudioTheme.px("icon-sm"), !boxMode ? "accent-text" : "text-secondary"));
    boxButton.setIcon(
        Icons.get("area", StudioTheme.px("icon-sm"), boxMode ? "accent-text" : "text-secondary"));
    guidance.setText(text);
    coordinates.setVisible(showCoordinates);
    revalidate();
    repaint();
  }

  Dimension fit(int availableWidth) {
    var pref = getPreferredSize();
    return new Dimension(Math.max(0, availableWidth), pref.height);
  }
}
