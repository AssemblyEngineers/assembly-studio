package org.assemblyengine.studio.actions;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Shared layout and link actions for offline documentation dialogs.
final class DocumentationPanel {
  private DocumentationPanel() {}

  static DialogScaffold create(
      String heading,
      String description,
      String limitation,
      String accessibleName,
      String componentPrefix,
      List<Source> sources,
      Browser browser) {
    var scaffold = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    var intro = scaffold.heading(heading).intro(description).introText();
    intro.setName(componentPrefix + "Description");
    scaffold.closeButton().setName(componentPrefix + "Close");

    var form = FormLayout.form();
    var note = Prose.of(limitation, "text-secondary");
    note.setName(componentPrefix + "Limitation");
    form.full(note);

    var status = Ui.small("Choose a document to open it in your browser.", "text-secondary");
    status.setName(componentPrefix + "Status");
    status.setHorizontalAlignment(SwingConstants.LEADING);
    status.getAccessibleContext().setAccessibleName("Documentation link status");
    form.full(status);
    var errorDetails = new StudioPanel(new java.awt.BorderLayout());
    errorDetails.setOpaque(false);
    errorDetails.setVisible(false);
    form.full(errorDetails);

    var paths = new ArrayList<Prose>(sources.size());
    var showLinks = new JCheckBox("Show exact links");
    showLinks.setOpaque(false);
    Runnable updateLinks =
        () -> {
          for (var path : paths) path.setVisible(showLinks.isSelected());
          scaffold.fit();
        };
    showLinks.addActionListener(event -> updateLinks.run());
    Runnable revealLinks =
        () -> {
          showLinks.setSelected(true);
          updateLinks.run();
        };
    for (var source : sources) {
      var path = Prose.mono(source.uri().toString(), "text-primary");
      path.setName(componentPrefix + "Link");
      path.getAccessibleContext().setAccessibleName(source.title() + " URL");
      path.setVisible(false);
      paths.add(path);

      var copy = Buttons.secondary("Copy link", Buttons.Height.COMPACT);
      copy.setName(componentPrefix + "CopyLink");
      copy.putClientProperty("studio.actionId", "edit.copy");
      copy.setToolTipText(source.uri().toString());
      copy.getAccessibleContext().setAccessibleName("Copy link to " + source.title());
      copy.addActionListener(event -> {
        try {
          if (GraphicsEnvironment.isHeadless()) throw new java.awt.HeadlessException();
          var clipboard = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard();
          clipboard.setContents(new StringSelection(source.uri().toString()), null);
          showDetails(errorDetails, componentPrefix, null);
          status.setText(source.title() + " link copied.");
        } catch (IllegalStateException | java.awt.HeadlessException | SecurityException error) {
          revealLinks.run();
          path.selectAll();
          path.requestFocusInWindow();
          status.setText("Could not copy the link. The exact link is selected below.");
          showDetails(errorDetails, componentPrefix, error);
        }
      });
      var open = Buttons.secondary(source.title(), Buttons.Height.COMPACT);
      open.setName(componentPrefix + "OpenLink");
      open.getAccessibleContext().setAccessibleName("Open " + source.title() + " in browser");
      open.addActionListener(event -> {
        open.setEnabled(false);
        showDetails(errorDetails, componentPrefix, null);
        status.setText("Opening " + source.title() + " in the browser…");
        new SwingWorker<Void, Void>() {
          @Override
          protected Void doInBackground() throws Exception {
            browser.open(source.uri());
            return null;
          }

          @Override
          protected void done() {
            var owner = SwingUtilities.getWindowAncestor(status);
            if (owner != null && !owner.isDisplayable()) return;
            open.setEnabled(true);
            try {
              get();
              showDetails(errorDetails, componentPrefix, null);
              status.setText("Opened " + source.title() + " in the browser.");
            } catch (InterruptedException error) {
              Thread.currentThread().interrupt();
              showBrowserFailure(status, revealLinks, copy);
              showDetails(errorDetails, componentPrefix, error);
            } catch (ExecutionException error) {
              showBrowserFailure(status, revealLinks, copy);
              showDetails(errorDetails, componentPrefix, error.getCause());
            }
          }
        }.execute();
      });
      form.full(FormLayout.inline(Ui.row(0, open), copy));
      form.full(path);
    }
    form.full(showLinks);
    form.getAccessibleContext().setAccessibleName(accessibleName);
    scaffold.body(form);
    return scaffold;
  }

  private static void showBrowserFailure(
      JLabel status, Runnable revealLinks, javax.swing.JButton copy) {
    revealLinks.run();
    status.setText("Could not open the browser.");
    copy.requestFocusInWindow();
  }

  private static void showDetails(JPanel holder, String prefix, Throwable problem) {
    holder.removeAll();
    if (problem != null) {
      var message = problem.getMessage();
      holder.add(
          ProblemDetails.disclosure(
              prefix + "Problem", message == null ? problem.toString() : message));
    }
    holder.setVisible(problem != null);
    DialogScaffold.refit(holder);
  }

  static void openInBrowser(URI uri) throws IOException {
    if (GraphicsEnvironment.isHeadless()
        || !Desktop.isDesktopSupported()
        || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
      throw new UnsupportedOperationException("Browser integration is unavailable");
    }
    Desktop.getDesktop().browse(uri);
  }

  @FunctionalInterface
  interface Browser {
    void open(URI uri) throws Exception;
  }

  record Source(String title, URI uri) {}
}
