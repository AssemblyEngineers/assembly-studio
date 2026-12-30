package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.jspecify.annotations.Nullable;

/// Shared read-only artifact list, asynchronous selection, and dialog lifecycle.
///
/// The standalone plan dialog puts its selected directory beside what Studio reads from it.
public class ArtifactBrowser extends DialogScaffold {
  record Listing(List<String> ids, String message, boolean available) {
    Listing(List<String> ids, String message) {
      this(ids, message, true);
    }

    Listing {
      ids = List.copyOf(ids);
      Objects.requireNonNull(message);
    }
  }

  enum Recovery {
    NONE("", null),
    RETRY("", null),
    CREATE_PLAN("Create plan…", "plan.again"),
    OPEN_SITE("Open site…", "file.open-site"),
    OPEN_PLAN_FOLDER("Open plan folder…", "file.open-plan");

    final String label;
    final @Nullable String actionId;

    Recovery(String label, @Nullable String actionId) {
      this.label = label;
      this.actionId = actionId;
    }
  }

  record Inspection(
      String text,
      @Nullable Object payload,
      @Nullable String diagnostic,
      boolean completed,
      Recovery recovery) {
    Inspection(String text, @Nullable Object payload) {
      this(text, payload, null, true, Recovery.NONE);
    }
  }

  interface Backend {
    Listing discover();

    String inspect(String id);

    default Inspection inspectSelection(String id) {
      return new Inspection(inspect(id), null);
    }
  }

  interface SelectionListener {
    void clear();

    void inspected(String id, @Nullable Object payload);
  }

  private static final SelectionListener NO_SELECTION_LISTENER =
      new SelectionListener() {
        public void clear() {}

        public void inspected(String id, @Nullable Object payload) {}
      };

  /// How many rows tall the list and the details are in a dialog.
  private static final int ROWS = 12;

  private static final int VISIBLE_LIST_ROWS = 4;

  private final @Nullable Backend backend;
  private final SelectionListener selectionListener;
  private final String kind;
  private final String prefix;
  private final boolean standalone;
  private final DefaultListModel<String> model = new DefaultListModel<>();
  private final JList<String> list = new JList<>(model);
  private final JTextArea details = new JTextArea();
  private final JScrollPane listScroll = new JScrollPane(list);
  private final JButton refresh = Buttons.secondary("Refresh");
  private final JButton next = Buttons.primary("");
  private final CardLayout detailCards = new CardLayout();
  private final JPanel detailContent = new StudioPanel(detailCards);
  private final JPanel output = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
  private final JPanel diagnosticHost = new StudioPanel(new BorderLayout());
  private final JLabel emptyTitle = Ui.heading("");
  private final JLabel emptyMessage = Ui.small("", "text-secondary");
  private final JButton emptyFix = Buttons.secondary("");
  private boolean emptyPresentation;
  private boolean listed;
  private @Nullable ActionContext actions;
  private Runnable readAction = () -> {};
  private Recovery recovery = Recovery.NONE;
  private @Nullable SwingWorker<?, ?> worker;
  private long generation;
  private boolean closed;
  private boolean publishingListing;
  private @Nullable String observationId;
  private @Nullable String observation;
  private @Nullable String requestedId;
  private String listingMessage = "";

  ArtifactBrowser(String kind, @Nullable Backend backend, Runnable closeDialog) {
    this(kind, backend, closeDialog, NO_SELECTION_LISTENER);
  }

  ArtifactBrowser(
      String kind,
      @Nullable Backend backend,
      Runnable closeDialog,
      SelectionListener selectionListener) {
    this(kind, backend, closeDialog, selectionListener, false);
  }

  ArtifactBrowser(
      String kind,
      @Nullable Backend backend,
      Runnable closeDialog,
      SelectionListener selectionListener,
      boolean standalone) {
    super(Width.WIDE, Risk.ORDINARY);
    heading(kind.equals("Plan") ? "Choose a saved plan." : "Choose an applied change.");
    this.selectionListener = selectionListener;
    this.kind = kind;
    prefix = kind.toLowerCase(Locale.ROOT) + "Browser";
    this.standalone = standalone;
    this.backend = backend;
    list.setName(prefix + kind + "s");
    list.getAccessibleContext().setAccessibleName(kind + " IDs");
    list.setVisibleRowCount(VISIBLE_LIST_ROWS);
    ListRows.install(list, id -> new ListRows.Cell(id, null));
    details.setName(prefix + "Details");
    details.getAccessibleContext().setAccessibleName(kind + " details");
    details.setEditable(false);
    details.setLineWrap(true);
    details.setWrapStyleWord(true);
    listScroll.setName(prefix + "List");
    listScroll.setBorder(Ui.line(1, 1, 1, 1));
    detailContent.setOpaque(false);
    var detailScroll = new JScrollPane(details);
    detailScroll.setBorder(Ui.line(1, 1, 1, 1));
    output.setOpaque(false);
    diagnosticHost.setOpaque(false);
    diagnosticHost.setVisible(false);
    output.add(detailScroll, BorderLayout.CENTER);
    output.add(diagnosticHost, BorderLayout.SOUTH);
    detailContent.add(output, "details");
    detailContent.add(new EmptyState("plan", emptyTitle, emptyMessage, emptyFix), "empty");
    emptyFix.setName(prefix + "EmptyAction");
    emptyFix.addActionListener(event -> takeNext());
    var columns = new StudioPanel(new Columns());
    columns.setOpaque(false);
    columns.add(listScroll);
    columns.add(detailContent);
    fill(columns, ROWS);
    list.addListSelectionListener(event -> {
      if (event.getValueIsAdjusting() || publishingListing) return;
      requestedId = null;
      selectionListener.clear();
      String id = list.getSelectedValue();
      if (!Objects.equals(id, observationId)) {
        observationId = null;
        observation = null;
      }
      if (id == null) {
        nextRequest();
        readControl("Refresh", this::discover);
        recovery = Recovery.NONE;
        emptyPresentation = !standalone;
        publish(listingMessage, null);
      } else inspect(id);
      updateNext();
    });
    refresh.setName(prefix + "Read");
    refresh.setEnabled(backend != null);
    refresh.addActionListener(event -> readAction.run());
    secondary(refresh);
    primary(next);
    onDismiss(() -> {
      close();
      closeDialog.run();
    });
    next.setName(prefix + "Next");
    next.setVisible(false);
    next.addActionListener(event -> takeNext());
    if (backend == null) {
      details.setText("Open a site to see its saved " + kind.toLowerCase(Locale.ROOT) + "s.");
      emptyPresentation = true;
      updateNext();
    } else discover();
  }

  public static void attachActions(JDialog dialog, ActionContext actions) {
    ((ArtifactBrowser) dialog.getContentPane()).attachActions(actions);
  }

  final void attachActions(ActionContext actions) {
    this.actions = Objects.requireNonNull(actions);
    updateNext();
  }

  private void takeNext() {
    if (closed) return;
    if (canSelect()) {
      list.setSelectedIndex(0);
      focusList();
      return;
    }
    var action = nextCommand();
    if (action.actionId == null
        || actions == null
        || actions.unavailableReason(action.actionId) != null) return;
    if (dialog() != null) {
      dismiss();
      // Attached actions are never taken away again.
      SwingUtilities.invokeLater(
          () -> MenuBars.dispatch(Objects.requireNonNull(actions), action.actionId));
    } else MenuBars.dispatch(actions, action.actionId);
  }

  private boolean canSelect() {
    return listed && !model.isEmpty() && list.getSelectedValue() == null;
  }

  private Recovery nextCommand() {
    if (backend == null) return Recovery.OPEN_SITE;
    if (!emptyPresentation) return recovery;
    if (listed && model.isEmpty() && !standalone) return Recovery.CREATE_PLAN;
    return Recovery.NONE;
  }

  private void updateNext() {
    boolean select = canSelect();
    var action = nextCommand();
    boolean available =
        !closed
            && (select
                || action.actionId != null
                    && actions != null
                    && actions.unavailableReason(action.actionId) == null);
    String label = select ? "Select " + kind.toLowerCase(Locale.ROOT) : action.label;
    @Nullable String id = select ? prefix + ".select" : action.actionId;
    next.setText(label);
    next.setActionCommand(id);
    next.setEnabled(available);
    next.setVisible(available && !emptyPresentation);
    emptyFix.setText(label);
    emptyFix.setActionCommand(id);
    emptyFix.setEnabled(available);
    emptyFix.setVisible(available && emptyPresentation);
    updateEmptyPresentation();
    if (dialog() != null) dialog().getRootPane().setDefaultButton(defaultButton());
  }

  @Override
  public JButton defaultButton() {
    if (emptyFix.isVisible() && emptyPresentation) return emptyFix;
    return next.isVisible() ? next : closeButton();
  }

  private void updateEmptyPresentation() {
    detailCards.show(detailContent, emptyPresentation ? "empty" : "details");
    if (!emptyPresentation) return;
    emptyTitle.setText(
        backend == null
            ? "No site open"
            : model.isEmpty()
                ? "No " + kind.toLowerCase(Locale.ROOT) + "s yet"
                : "No " + kind.toLowerCase(Locale.ROOT) + " selected");
    emptyMessage.setText(details.getText().replace('\n', ' '));
    emptyMessage.getAccessibleContext().setAccessibleName(emptyMessage.getText());
  }

  private void showDetails() {
    emptyPresentation = false;
    detailCards.show(detailContent, "details");
  }

  final void useDetailTabs(JTabbedPane tabs) {
    detailContent.remove(output);
    tabs.insertTab("Summary", null, output, null, 0);
    tabs.setSelectedComponent(output);
    detailContent.add(tabs, "details");
    updateEmptyPresentation();
  }

  void refresh() {
    discover();
  }

  void selectId(String id) {
    requestedId = id;
    if (model.contains(id)) {
      requestedId = null;
      list.setSelectedValue(id, true);
    } else {
      discover();
    }
  }

  void focusList() {
    list.requestFocusInWindow();
  }

  /// Opens a browser beside the other windows. The factory is given what the browser runs after its
  /// window closes.
  static JDialog show(
      @Nullable Component parent, String title, Function<Runnable, ArtifactBrowser> create) {
    return create.apply(() -> {}).show(parent, title);
  }

  private void discover() {
    if (closed || backend == null) return;
    listed = false;
    recovery = Recovery.NONE;
    selectionListener.clear();
    String selected = requestedId != null ? requestedId : list.getSelectedValue();
    String previous = staleObservation(selected);
    progress("Loading " + kind.toLowerCase(Locale.ROOT) + " folder", this::discover, previous);
    run(
        () -> backend.discover(),
        result -> {
          if (!result.available()) {
            discoveryFailed(result.message(), previous);
            return;
          }
          listed = true;
          listingMessage = result.message();
          requestedId = null;
          // Replacing the model must not launch inspections for intermediate selection changes.
          publishingListing = true;
          try {
            model.clear();
            result.ids().forEach(model::addElement);
            if (selected != null && result.ids().contains(selected)) {
              list.setSelectedValue(selected, true);
            }
          } finally {
            publishingListing = false;
          }
          if (list.getSelectedValue() != null) inspect(list.getSelectedValue());
          else {
            observationId = null;
            observation = null;
            readControl("Refresh", this::discover);
            emptyPresentation = !standalone;
            publish(listingMessage, null);
            updateNext();
          }
        },
        error -> discoveryFailed(error.toString(), previous));
  }

  private void discoveryFailed(String reason, String previous) {
    readControl("Retry", this::discover);
    publish(
        "Studio couldn’t read the "
            + kind.toLowerCase(Locale.ROOT)
            + " folder."
            + (model.isEmpty() ? "" : " The list may be out of date.")
            + previous,
        reason);
  }

  private void inspect(String id) {
    if (closed) return;
    selectionListener.clear();
    recovery = Recovery.NONE;
    String previous = staleObservation(id);
    progress(
        "Reading " + kind.toLowerCase(Locale.ROOT) + " " + CommandDefaults.shortId(id),
        () -> inspect(id),
        previous);
    run(
        // Only a backend's listing fills the list, so a selected id has one.
        () -> Objects.requireNonNull(backend).inspectSelection(id),
        result -> {
          recovery = result.recovery();
          boolean retry = recovery == Recovery.RETRY;
          readControl(retry ? "Retry" : "Refresh", retry ? () -> inspect(id) : this::discover);
          if (result.completed()) {
            observationId = id;
            observation = result.text();
          }
          publish(result.text() + (result.completed() ? "" : previous), result.diagnostic());
          selectionListener.inspected(id, result.payload());
          updateNext();
        },
        error -> {
          readControl("Retry", () -> inspect(id));
          publish(
              "Studio couldn’t read "
                  + kind.toLowerCase(Locale.ROOT)
                  + " "
                  + CommandDefaults.shortId(id)
                  + "."
                  + previous,
              kind + " ID: " + id + "\n" + error);
        });
  }

  private void progress(String message, Runnable restart, String previous) {
    showDetails();
    updateNext();
    readControl(
        "Cancel",
        () -> {
          nextRequest();
          readControl("Refresh", restart);
          publish("Reading cancelled." + previous, null);
        });
    publish(message + previous, null);
  }

  private void readControl(String label, Runnable action) {
    readAction = action;
    refresh.setText(label);
    refresh.setActionCommand(prefix + "." + label.toLowerCase(Locale.ROOT));
  }

  private void publish(String message, @Nullable String diagnostic) {
    diagnosticHost.removeAll();
    diagnosticHost.setVisible(diagnostic != null);
    if (diagnostic != null)
      diagnosticHost.add(ProblemDetails.disclosure(prefix + "RawDetails", diagnostic));
    details.setText(message);
    details.setCaretPosition(0);
    detailContent.revalidate();
    detailContent.repaint();
  }

  private String staleObservation(@Nullable String selected) {
    return observation != null && !observation.isBlank() && Objects.equals(selected, observationId)
        ? "\n\nPrevious result may be out of date:\n" + observation
        : "";
  }

  private <T> void run(Callable<T> task, Consumer<T> accept, Consumer<Throwable> failed) {
    long request = nextRequest();
    worker =
        new SwingWorker<T, Void>() {
          @Override
          protected T doInBackground() throws Exception {
            return task.call();
          }

          @Override
          protected void done() {
            if (closed || generation != request) return;
            worker = null;
            try {
              accept.accept(get());
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            } catch (ExecutionException e) {
              failed.accept(e.getCause());
            } catch (CancellationException e) {
              /* Selection changes and closing cancel pending work. */
            }
          }
        };
    worker.execute();
  }

  private long nextRequest() {
    generation++;
    if (worker != null) {
      worker.cancel(true);
      worker = null;
    }
    return generation;
  }

  public void close() {
    if (closed) return;
    closed = true;
    selectionListener.clear();
    nextRequest();
  }

  /// The list of ids in a third of the width and the details in the rest.
  private static final class Columns implements LayoutManager {
    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    private static int gap() {
      return StudioTheme.px("space-8");
    }

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      var list = parent.getComponent(0).getPreferredSize();
      var details = parent.getComponent(1).getPreferredSize();
      return new Dimension(
          list.width + gap() + details.width, Math.max(list.height, details.height));
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      return new Dimension(0, 0);
    }

    @Override
    public void layoutContainer(Container parent) {
      int width = parent.getWidth();
      int height = parent.getHeight();
      var list = parent.getComponent(0);
      int listWidth = (width - gap()) / 3;
      list.setBounds(0, 0, listWidth, height);
      parent.getComponent(1).setBounds(listWidth + gap(), 0, width - listWidth - gap(), height);
    }
  }
}
