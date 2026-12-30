package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

public final class ProblemDetails {
  private ProblemDetails() {}

  public static JComponent disclosure(String name, String detail) {
    return disclosure(name, detail, "Problem details");
  }

  /// The details of a command that succeeded: the same disclosure, but nothing in it calls the
  /// output a problem, since a screen reader reads its name where a sighted builder reads a result.
  public static JComponent outcome(String name, String detail) {
    return disclosure(name, detail, "Command details");
  }

  private static JComponent disclosure(String name, String detail, String accessibleName) {
    var output = new JTextArea(detail, 4, 1);
    output.setFont(StudioTheme.font("code-small"));
    output.setEditable(false);
    output.setLineWrap(true);
    output.setWrapStyleWord(true);
    output.setCaretPosition(0);
    return disclosure(name, detail, output, new JScrollPane(output), accessibleName);
  }

  /// Details that are a few sentences of exact text: they wrap at separators to the width they have
  /// and grow to fit, with no scroll bar inside the page.
  public static JComponent prose(String name, String detail) {
    var output = Prose.mono(detail, "text-primary");
    return disclosure(name, detail, output, output, "Problem details");
  }

  private static JComponent disclosure(
      String name, String detail, JTextArea output, JComponent body, String accessibleName) {
    output.setName(name + "Output");
    output.getAccessibleContext().setAccessibleName(accessibleName);
    var copy = Buttons.secondary("Copy", Buttons.Height.COMPACT);
    copy.setName(name + "Copy");
    copy.setActionCommand("edit.copy");
    copy.getAccessibleContext().setAccessibleName("Copy details");
    var feedback = Ui.small("", "text-secondary");
    copy.addActionListener(event -> {
      try {
        Toolkit.getDefaultToolkit()
            .getSystemClipboard()
            .setContents(new StringSelection(detail), null);
        feedback.setText("Copied details.");
      } catch (java.awt.HeadlessException | IllegalStateException unavailable) {
        output.requestFocusInWindow();
        output.selectAll();
        feedback.setText("The clipboard is unavailable.");
      }
    });
    int gap = StudioTheme.px("space-4");
    return new Disclosure("Details", name, Ui.column(gap, body, Ui.row(gap, copy, feedback)));
  }

  public static void show(
      @Nullable Component parent,
      String title,
      String headline,
      @Nullable String reason,
      @Nullable String detail,
      String actionId,
      @Nullable Runnable retry) {
    // A converted world refuses every write alike: the refusal is the message, with no retry.
    var converted = NewerWorld.saidIn(reason) || NewerWorld.saidIn(detail);
    var heading = converted ? NewerWorld.TITLE : headline;
    var intro = converted ? NewerWorld.TEXT : reason;
    var again = converted ? null : retry;
    var dialog = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    dialog.heading(heading);
    if (intro != null) dialog.intro(intro);
    if (detail != null) dialog.body(disclosure("problemDetails", detail));
    if (again != null) {
      var button = dialog.primary("Retry");
      button.setActionCommand(actionId);
      button.setName("problemRetry");
      button.addActionListener(event -> {
        dialog.dismiss();
        SwingUtilities.invokeLater(again);
      });
    }
    dialog.showModal(parent, title);
  }
}
