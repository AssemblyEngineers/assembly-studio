package org.assemblyengine.studio.actions;

import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.HeadlessException;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import javax.swing.JButton;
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
import org.jspecify.annotations.Nullable;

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
    var intro = Objects.requireNonNull(scaffold.heading(heading).intro(description).introText());
    intro.setName(componentPrefix + "Description");
    scaffold.closeButton().setName(componentPrefix + "Close");

    var form = FormLayout.form();
    var note = Prose.of(limitation, "text-secondary");
    note.setName(componentPrefix + "Limitation");
    form.full(note);

    new DocumentLinks(scaffold, componentPrefix, browser).appendTo(form, sources);
    form.getAccessibleContext().setAccessibleName(accessibleName);
    scaffold.body(form);
    return scaffold;
  }

  /// Each source has its own open button and URL, while the dialog shares status and recovery.
  private static final class DocumentLinks {
    private final DialogScaffold scaffold;
    private final String prefix;
    private final Browser browser;
    private final JLabel status =
        Ui.small("Choose a document to open it in your browser.", "text-secondary");
    private final JPanel errorDetails = new StudioPanel(new BorderLayout());
    private final List<Prose> paths = new ArrayList<>();
    private final JCheckBox showLinks = new JCheckBox("Show exact links");

    private DocumentLinks(DialogScaffold scaffold, String prefix, Browser browser) {
      this.scaffold = scaffold;
      this.prefix = prefix;
      this.browser = browser;
      status.setName(prefix + "Status");
      status.setHorizontalAlignment(SwingConstants.LEADING);
      status.getAccessibleContext().setAccessibleName("Documentation link status");
      errorDetails.setOpaque(false);
      errorDetails.setVisible(false);
      showLinks.setOpaque(false);
      showLinks.addActionListener(event -> updateLinks());
    }

    private void appendTo(FormLayout.Form form, List<Source> sources) {
      form.full(status);
      form.full(errorDetails);
      for (var source : sources) {
        var path = exactLink(source);
        var copy = copyButton(source, path);
        var open = Buttons.secondary(source.title(), Buttons.Height.COMPACT);
        open.setName(prefix + "OpenLink");
        open.getAccessibleContext().setAccessibleName("Open " + source.title() + " in browser");
        open.addActionListener(event -> open(source, open, copy));
        form.full(FormLayout.inline(Ui.row(0, open), copy));
        form.full(path);
      }
      form.full(showLinks);
    }

    private Prose exactLink(Source source) {
      var path = Prose.mono(source.uri().toString(), "text-primary");
      path.setName(prefix + "Link");
      path.getAccessibleContext().setAccessibleName(source.title() + " URL");
      path.setVisible(false);
      paths.add(path);
      return path;
    }

    private void updateLinks() {
      for (var path : paths) path.setVisible(showLinks.isSelected());
      scaffold.fit();
    }

    private void revealLinks() {
      showLinks.setSelected(true);
      updateLinks();
    }

    private JButton copyButton(Source source, Prose path) {
      var copy = Buttons.secondary("Copy link", Buttons.Height.COMPACT);
      copy.setName(prefix + "CopyLink");
      copy.putClientProperty("studio.actionId", "edit.copy");
      copy.setToolTipText(source.uri().toString());
      copy.getAccessibleContext().setAccessibleName("Copy link to " + source.title());
      copy.addActionListener(event -> copyLink(source, path));
      return copy;
    }

    private void copyLink(Source source, Prose path) {
      try {
        if (GraphicsEnvironment.isHeadless()) throw new HeadlessException();
        var clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
        clipboard.setContents(new StringSelection(source.uri().toString()), null);
        showDetails(null);
        status.setText(source.title() + " link copied.");
      } catch (IllegalStateException | HeadlessException | SecurityException error) {
        revealLinks();
        path.selectAll();
        path.requestFocusInWindow();
        status.setText("Studio couldn’t copy the link. The exact link is selected below.");
        showDetails(error);
      }
    }

    private void open(Source source, JButton open, JButton copy) {
      open.setEnabled(false);
      showDetails(null);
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
            showDetails(null);
            status.setText("Opened " + source.title() + " in the browser.");
          } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            showBrowserFailure(copy, error);
          } catch (ExecutionException error) {
            showBrowserFailure(copy, error.getCause());
          }
        }
      }.execute();
    }

    private void showBrowserFailure(JButton copy, @Nullable Throwable problem) {
      revealLinks();
      status.setText("Studio couldn’t open the browser.");
      copy.requestFocusInWindow();
      showDetails(problem);
    }

    private void showDetails(@Nullable Throwable problem) {
      errorDetails.removeAll();
      if (problem != null) {
        var message = problem.getMessage();
        errorDetails.add(
            ProblemDetails.disclosure(
                prefix + "Problem", message == null ? problem.toString() : message));
      }
      errorDetails.setVisible(problem != null);
      DialogScaffold.refit(errorDetails);
    }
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
