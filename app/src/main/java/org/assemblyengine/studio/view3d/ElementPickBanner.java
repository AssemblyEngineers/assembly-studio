package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The bar over the canvas while an element pick is active: what the pick is for, how to choose,
/// the accepted element under the pointer, and a way out.
///
/// It names the element in text, and to assistive technology says when no accepted element is under
/// the pointer. Where the bar sits, and what is outlined in the view, is the pane's to decide.
final class ElementPickBanner {
  private final JLabel prompt = Ui.small("", "text-primary");
  private final JLabel target = Ui.small("", "cad-hover");
  private final PaneContent bar;

  /// @param cancel ends the pick, from the bar's Cancel button
  ElementPickBanner(Runnable cancel) {
    var instruction =
        Ui.small("Point at an element or use arrow keys, then press Enter.", "text-secondary");
    var stop = Buttons.quiet("Cancel", Buttons.Height.COMPACT);
    prompt.setName("elementPickPrompt");
    prompt.setFont(StudioTheme.font("ui-caption"));
    instruction.setName("elementPickInstruction");
    target.setName("elementPickTarget");
    target.getAccessibleContext().setAccessibleName("Current element");
    target.setVisible(false);
    stop.getAccessibleContext().setAccessibleName("Cancel picking from view");
    stop.addActionListener(event -> cancel.run());
    JPanel body = new StudioPanel(new BorderLayout(StudioTheme.px("space-12"), 0));
    body.setOpaque(false);
    body.add(Ui.column(StudioTheme.px("space-2"), prompt, instruction), BorderLayout.CENTER);
    body.add(Ui.row(StudioTheme.px("space-8"), target, stop), BorderLayout.EAST);
    bar = PaneContent.bar(body);
    bar.setName("elementPickBanner");
    bar.getAccessibleContext().setAccessibleName("Pick from view");
    bar.getAccessibleContext()
        .setAccessibleDescription(
            "Point at an element or use arrow keys, then press Enter. Escape cancels.");
    bar.setVisible(false);
  }

  PaneContent bar() {
    return bar;
  }

  /// Shows the bar with what the pick is for.
  void show(String text) {
    prompt.setText(text);
    bar.setVisible(true);
  }

  /// Names the accepted element under the pointer, or none for null.
  void target(@Nullable String name) {
    target.setText(name == null ? "" : name);
    target.setVisible(name != null);
    target
        .getAccessibleContext()
        .setAccessibleDescription(
            name == null ? "No accepted element is under the pointer." : "Current element " + name);
  }

  void hide() {
    bar.setVisible(false);
  }
}
