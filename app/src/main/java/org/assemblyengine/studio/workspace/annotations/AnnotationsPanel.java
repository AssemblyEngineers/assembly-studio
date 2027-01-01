package org.assemblyengine.studio.workspace.annotations;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.HeadlessException;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.AbstractListModel;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.ListSelectionListener;
import javax.swing.text.View;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.AnnotationCanvas;
import org.assemblyengine.studio.view3d.AnnotationLayer;
import org.assemblyengine.studio.view3d.Coordinates;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.jspecify.annotations.Nullable;

/// The working notes beside the Inspector, with one serial background owner for file reads and
/// merge writes. Polling also sees replacements made by an agent, not just in-place edits.
public final class AnnotationsPanel extends StudioPanel implements AutoCloseable {
  private static final String EMPTY_TEXT = "Add a note for this site.";
  private static final String DISCUSS = "agent.attach-annotation";
  private final DemoSite site;
  private final AnnotationLayer layer;
  private final View3dPane scene;
  private final ActionContext actions;
  private final NoteModel noteModel = new NoteModel();
  private final JList<Annotation> list =
      new JList<>(noteModel) {
        @Override
        public void setBounds(int x, int y, int width, int height) {
          boolean resized = width != getWidth();
          super.setBounds(x, y, width, height);
          if (resized) noteModel.resized();
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
          return true;
        }

        @Override
        public @Nullable String getToolTipText(MouseEvent event) {
          int index = locationToIndex(event.getPoint());
          if (index < 0 || !getCellBounds(index, index).contains(event.getPoint())) return null;
          var address = noteModel.getElementAt(index).addressLabel();
          return address.isEmpty() ? null : address;
        }
      };
  private final JLabel notice = Ui.small("Loading annotations", "text-secondary");
  private final JPanel readDetails = new StudioPanel(new BorderLayout());
  private final CardLayout cards = new CardLayout();
  private final JPanel content = new StudioPanel(cards);
  private final JLabel empty = Ui.small(EMPTY_TEXT, "text-secondary");
  private final JLabel emptyTitle = Ui.heading("No annotations yet");
  private final JButton emptyFix = Buttons.secondary("Annotate on canvas", Buttons.Height.COMPACT);
  private String emptyAction = "annotations.add-by-click";
  private final Map<String, JButton> buttons = new LinkedHashMap<>();
  private final JButton noteActions = iconButton("more", "Annotation actions");
  private final Component addGap = Box.createHorizontalStrut(StudioTheme.px("space-4"));
  private final CompletableFuture<Void> drained = new CompletableFuture<>();
  private final ScheduledThreadPoolExecutor worker =
      new ScheduledThreadPoolExecutor(1, Thread.ofVirtual().name("studio-annotations").factory()) {
        @Override
        protected void terminated() {
          drained.complete(null);
        }
      };
  private Function<Ray, Optional<AnnotationCanvas.DesignPick>> designPicker =
      ray -> Optional.empty();
  private Consumer<DialogScaffold> addPrompt = form -> form.showModal(this, "Add annotation");
  private Supplier<Optional<Annotations.Target>> selection = Optional::empty;
  private Supplier<Optional<List<LanguageServer.Element>>> settledDesign = Optional::empty;
  private final NoteLinks links;
  private final NoteDoubts doubts;
  private Set<String> remembered = Set.of();
  private final Annotations storage;
  private Annotations.Notes recorded = new Annotations.Notes(List.of(), Map.of());
  private Function<ShapeId, Optional<ElementShapes.Shape>> addressedShape =
      part -> Optional.empty();
  private BiConsumer<String, DesignHistory.Replay> history = (name, replay) -> {};
  private List<Annotation> notes = List.of();

  /// A link Studio saw go missing or become doubtful, kept until the file records it or the note's
  /// association changes. A name that returns later does not restore a link seen missing.
  private record Observed(
      Annotation note, NoteLink link, boolean persist, Optional<String> revision) {}

  private final Map<String, Observed> observed = new LinkedHashMap<>();
  private final Set<String> savingLinks = new HashSet<>();
  private boolean loading = true;
  private Runnable changed = () -> {};
  private Supplier<@Nullable String> held = () -> null;
  private final List<Runnable> notesChanged = new CopyOnWriteArrayList<>();
  private boolean writing;
  private boolean refreshingList;
  private @Nullable String menuTargetId;
  private volatile boolean closed;

  public AnnotationsPanel(
      DemoSite site, AnnotationLayer layer, View3dPane scene, ActionContext actions) {
    this(site, layer, scene, actions, null);
  }

  public AnnotationsPanel(
      DemoSite site,
      AnnotationLayer layer,
      View3dPane scene,
      ActionContext actions,
      @Nullable Path state) {
    super(new BorderLayout());
    this.site = site;
    var world = site.world().map(inspection -> inspection.format()).orElse(null);
    storage = new Annotations(site.root(), world);
    links = new NoteLinks(world);
    doubts = new NoteDoubts(world, state);
    this.layer = layer;
    this.scene = scene;
    this.actions = actions;
    StudioTheme.bg(this, "surface-panel");
    StudioTheme.bg(list, "surface-panel");
    list.setName("annotations-list");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setCellRenderer(new NoteRenderer(this::linkText));
    list.setToolTipText("");
    list.addListSelectionListener(event -> {
      if (event.getValueIsAdjusting() || refreshingList) return;
      refreshButtons();
      scene.annotationCanvas().notesChanged();
      var selected = list.getSelectedValue();
      if (selected != null) frame(selected);
    });
    installContextMenu();
    var annotate = Buttons.secondary("Annotate", Buttons.Height.COMPACT);
    int padding = StudioTheme.px("space-6");
    annotate.setMargin(new Insets(0, padding, 0, padding));
    var addBox = iconButton("area", "Annotate box on canvas");
    var addAt = iconButton("go-to", "Add annotation at coordinates…");
    var copy = iconButton("copy", "Copy");
    noteActions.setName("annotations.note-actions");
    noteActions.addActionListener(event -> {
      var target = selectedNote();
      if (target != null) noteMenu(target, false).show(noteActions, 0, noteActions.getHeight());
    });
    bindButton("annotations.add-by-click", annotate);
    bindButton("annotations.add-box", addBox);
    bindButton("annotations.add-at", addAt);
    bindButton("annotations.copy", copy);
    int gap = StudioTheme.px("space-6");
    var body = new StudioPanel(new BorderLayout(0, gap));
    body.setOpaque(false);
    body.add(Ui.row(0, annotate, addGap, addBox, addAt, copy, noteActions), BorderLayout.NORTH);
    empty.setName("annotations-empty");
    emptyFix.setName("annotationsEmptyAction");
    emptyFix.addActionListener(event -> actions.run(emptyAction));
    content.setOpaque(false);
    var scroll = new JScrollPane(list);
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    content.add(scroll, "notes");
    content.add(new EmptyState("annotation", emptyTitle, empty, emptyFix), "empty");
    body.add(content, BorderLayout.CENTER);
    var footer = Ui.row(gap, notice);
    if (site.isDemo()) {
      var open = Buttons.quiet("Open site…", Buttons.Height.COMPACT);
      bindButton("file.open-site", open);
      footer.add(Box.createHorizontalGlue());
      footer.add(open);
    }
    readDetails.setOpaque(false);
    readDetails.setVisible(false);
    body.add(Ui.column(gap, readDetails, footer), BorderLayout.SOUTH);
    add(PaneContent.fill(body), BorderLayout.CENTER);
    scene.annotationCanvas().bind(new CanvasHost());
    showListActions(false);
    refreshButtons();
    refresh();
    if (!site.isDemo()) worker.scheduleWithFixedDelay(() -> load(null), 1, 1, TimeUnit.SECONDS);
  }

  private void installContextMenu() {
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            showIfPopup(event);
          }

          @Override
          public void mouseReleased(MouseEvent event) {
            showIfPopup(event);
          }

          private void showIfPopup(MouseEvent event) {
            if (!event.isPopupTrigger()) return;
            var menu = contextMenuAt(event.getPoint());
            if (menu != null) menu.show(list, event.getX(), event.getY());
          }
        });
    String key = "annotations.context-menu";
    list.getInputMap().put(KeyStroke.getKeyStroke("CONTEXT_MENU"), key);
    list.getInputMap().put(KeyStroke.getKeyStroke("shift F10"), key);
    list.getActionMap()
        .put(
            key,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                int selected = list.getSelectedIndex();
                if (selected < 0) return;
                list.ensureIndexIsVisible(selected);
                var bounds = list.getCellBounds(selected, selected);
                noteMenu(list.getSelectedValue(), true)
                    .show(list, bounds.x, bounds.y + bounds.height);
              }
            });
    bindListKey("ENTER", "annotations.edit");
    bindListKey("DELETE", "annotations.remove");
    bindListKey("BACK_SPACE", "annotations.remove");
  }

  private void bindListKey(String stroke, String id) {
    list.getInputMap().put(KeyStroke.getKeyStroke(stroke), id);
    list.getActionMap()
        .put(
            id,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                actions.run(id);
              }
            });
  }

  @Nullable JPopupMenu contextMenuAt(Point point) {
    int index = list.locationToIndex(point);
    return index >= 0 && list.getCellBounds(index, index).contains(point)
        ? noteMenu(noteModel.getElementAt(index), true)
        : null;
  }

  private JPopupMenu noteMenu(Annotation target, boolean includeCopy) {
    var menu = new JPopupMenu();
    addNoteMenuItem(menu, target, "annotations.frame");
    if (includeCopy) addNoteMenuItem(menu, target, "annotations.copy");
    addNoteMenuItem(menu, target, "annotations.edit");
    addNoteMenuItem(menu, target, "annotations.relink");
    addNoteMenuItem(menu, target, DISCUSS);
    addNoteMenuItem(
        menu,
        target,
        target.status() == Annotation.Status.DONE ? "annotations.reopen" : "annotations.mark-done");
    menu.addSeparator();
    addNoteMenuItem(menu, target, "annotations.remove");
    return menu;
  }

  private void addNoteMenuItem(JPopupMenu menu, Annotation target, String command) {
    var item = new JMenuItem(Actions.get(command).name());
    item.setActionCommand(command);
    withMenuTarget(
        target.id(),
        () -> {
          var reason = actions.unavailableReason(command);
          item.setEnabled(reason == null);
          item.setToolTipText(reason);
          item.getAccessibleContext().setAccessibleDescription(reason);
        });
    item.addActionListener(event -> {
      // The agent attaches the selected note, so discussing a row first selects it.
      if (command.equals(DISCUSS)) select(target.id());
      withMenuTarget(target.id(), () -> actions.run(command));
    });
    menu.add(item);
  }

  private void withMenuTarget(String target, Runnable action) {
    var previous = menuTargetId;
    menuTargetId = target;
    try {
      action.run();
    } finally {
      menuTargetId = previous;
    }
  }

  private @Nullable Annotation actionTarget() {
    if (menuTargetId == null) return selectedNote();
    for (var note : notes) if (note.id().equals(menuTargetId)) return note;
    return null;
  }

  private static JButton iconButton(String icon, String name) {
    var button = Buttons.quiet(Icons.get(icon), name, Buttons.Height.COMPACT);
    button.setFocusable(true);
    return button;
  }

  private JButton button(String id) {
    return Objects.requireNonNull(buttons.get(id), id);
  }

  private void showListActions(boolean visible) {
    button("annotations.add-by-click").setVisible(visible);
    addGap.setVisible(visible);
    button("annotations.copy").setVisible(visible);
    noteActions.setVisible(visible);
  }

  private void bindButton(String id, JButton button) {
    button.setName(id);
    button.addActionListener(event -> actions.run(id));
    buttons.put(id, button);
  }

  public void picker(Function<Ray, Optional<Annotation.Position>> picker) {
    designPicker =
        ray ->
            picker.apply(ray).map(cell -> new AnnotationCanvas.DesignPick(cell, Optional.empty()));
  }

  public void designPicker(Function<Ray, Optional<AnnotationCanvas.DesignPick>> picker) {
    designPicker = picker;
  }

  public void onChanged(Runnable listener) {
    changed = listener;
  }

  /// Sets why the window lets no note change now, for the popover and the canvas, which change
  /// notes without a command.
  public void holdWhile(Supplier<@Nullable String> reason) {
    held = reason;
  }

  /// Calls the listener on the event thread each time the list of notes changes, whether Studio
  /// wrote the file or another process did.
  ///
  /// @return a handle that removes the listener
  public Runnable onNotesChanged(Runnable listener) {
    notesChanged.add(listener);
    return () -> notesChanged.remove(listener);
  }

  /// Supplies the elements of the design the engine last settled, or empty while it checks. Only a
  /// settled design can establish that a note's element is gone or replaced.
  void settledDesign(Supplier<Optional<List<LanguageServer.Element>>> design) {
    settledDesign = design;
    elementsChanged();
  }

  public Path file() {
    return storage.file();
  }

  public void elementsChanged() {
    rememberLinks();
    list.repaint();
    refreshButtons();
  }

  /// Hears that an element is about to be renamed in the design and in the notes.
  ///
  /// @return told once the files are written, with whether they now hold the new name
  public Consumer<Boolean> renaming(Path file, String from, String to) {
    var path = file.toString().replace(file.getFileSystem().getSeparator(), "/");
    var rename = new NoteLinks.Rename(path, from, to);
    links.renaming(rename);
    return renamed -> {
      if (closed) return;
      refresh()
          .whenComplete((read, failure) ->
              SwingUtilities.invokeLater(() -> {
                rename.ended(renamed);
                if (!closed) elementsChanged();
              }));
    };
  }

  /// What Studio can say about the element the note was made on.
  NoteLink link(Annotation note) {
    var seen = observed.get(note.id());
    if (seen != null) return seen.link();
    return links.judge(note, recorded.link(note.id()), settledDesign.get());
  }

  /// Whether the note has lost its link to a declaration.
  boolean lost(Annotation note) {
    return link(note) instanceof NoteLink.Missing;
  }

  /// What the note's row says about its target: the element and design file, and what is known of
  /// the link when it is not plainly there.
  String linkText(Annotation note) {
    var target = note.addressLabel() + note.file().map(file -> " · " + file).orElse("");
    return switch (link(note)) {
      case NoteLink.General general -> "";
      case NoteLink.Linked linked -> {
        var element = linked.element();
        if (note.element().equals(Optional.of(element.name()))) yield target;
        var label = note.memberAddress().map(part -> " › " + part.label()).orElse("");
        yield element.name() + label + " · " + element.path();
      }
      case NoteLink.Unsettled unsettled -> target;
      case NoteLink.Missing missing -> "Was on " + target + ". Link it to an element again.";
      case NoteLink.Uncertain uncertain ->
          "On "
              + target
              + "? "
              + uncertain.reason()
              + " Select the element the note belongs to and link it.";
    };
  }

  private void rememberLinks() {
    var ids = notes.stream().map(Annotation::id).toList();
    observed.keySet().retainAll(ids);
    links.retain(ids);
    links.settle(settledDesign.get());
    for (var note : notes) observeLink(note);
    queueLinks();
  }

  private void observeLink(Annotation note) {
    var seen = observed.get(note.id());
    var saved = recorded.link(note.id());
    if (seen != null
        && (recordedState(note, seen.link())
            || !Annotations.sameAssociation(seen.note(), note)
            || !seen.revision().equals(saved.revision()))) observed.remove(note.id());
    if (observed.containsKey(note.id())) return;
    var link =
        remembered.contains(note.id()) && !note.lostAssociation()
            ? new NoteLink.Uncertain(NoteLinks.REPLACED)
            : links.judge(note, saved, settledDesign.get());
    if ((link instanceof NoteLink.Missing || link instanceof NoteLink.Uncertain)
        && !recordedState(note, link)) {
      boolean persist = !remembered.contains(note.id()) && links.needsRecording(note.id());
      observed.put(note.id(), new Observed(note, link, persist, saved.revision()));
      if (!persist && !closed && !site.isDemo()) worker.execute(() -> doubts.remember(note, saved));
    }
  }

  private boolean recordedState(Annotation note, NoteLink link) {
    return note.lostAssociation()
        || link instanceof NoteLink.Uncertain && recorded.link(note.id()).uncertain();
  }

  private void queueLinks() {
    if (closed || site.isDemo()) return;
    var pending =
        observed.values().stream()
            .filter(Observed::persist)
            .filter(seen -> savingLinks.add(seen.note().id()))
            .toList();
    if (pending.isEmpty()) return;
    worker.execute(() -> persistLinks(pending));
  }

  private void persistLinks(List<Observed> pending) {
    var ids = pending.stream().map(seen -> seen.note().id()).toList();
    try {
      storage.markLost(notesWith(pending, NoteLink.Missing.class));
      storage.markUncertain(notesWith(pending, NoteLink.Uncertain.class));
      // Publish the refreshed notes before releasing the in-flight IDs on the event thread.
      load(null);
    } catch (IOException failure) {
      SwingUtilities.invokeLater(() -> finishLinks(ids, failure));
      return;
    }
    SwingUtilities.invokeLater(() -> finishLinks(ids, null));
  }

  private static List<Annotation> notesWith(List<Observed> pending, Class<?> link) {
    return pending.stream()
        .filter(seen -> link.isInstance(seen.link()))
        .map(Observed::note)
        .toList();
  }

  private void finishLinks(List<String> ids, @Nullable IOException failure) {
    ids.forEach(savingLinks::remove);
    if (failure != null && !closed)
      actions.status(
          failure instanceof NewerWorld.Refused
              ? NewerWorld.SENTENCE
              : "Studio couldn’t save the annotation’s link. Check the annotations file.");
  }

  void selection(Supplier<Optional<Annotations.Target>> supplier) {
    selection = supplier;
  }

  void addressedShape(Function<ShapeId, Optional<ElementShapes.Shape>> lookup) {
    addressedShape = lookup;
  }

  public void onHistory(BiConsumer<String, DesignHistory.Replay> listener) {
    history = listener;
  }

  public boolean saving() {
    return writing;
  }

  void addPromptForTest(Consumer<DialogScaffold> prompt) {
    addPrompt = prompt;
  }

  public boolean loading() {
    return loading;
  }

  public List<Annotation> notes() {
    return notes;
  }

  public @Nullable Annotation selectedNote() {
    return list.getSelectedValue();
  }

  public Runnable onNoteSelection(Runnable listener) {
    ListSelectionListener changed =
        event -> {
          if (!event.getValueIsAdjusting()) listener.run();
        };
    list.addListSelectionListener(changed);
    return () -> list.removeListSelectionListener(changed);
  }

  void select(String id) {
    for (int i = 0; i < notes.size(); i++)
      if (notes.get(i).id().equals(id)) {
        list.setSelectedIndex(i);
        list.ensureIndexIsVisible(i);
        return;
      }
  }

  public @Nullable String unavailableReason(String id) {
    if (closed) return "This site is closed.";
    return switch (id) {
      case "annotations.refresh" -> null;
      case "annotations.add-at", "annotations.add-by-click", "annotations.add-box" ->
          site.isDemo()
              ? "Recorded annotations are read-only. Open a local site to add a note."
              : writing ? "Wait for the annotation to be saved." : null;
      case "annotations.edit",
          "annotations.remove",
          "annotations.mark-done",
          "annotations.reopen" -> {
        if (site.isDemo()) yield "Recorded annotations are read-only.";
        if (writing) yield "Wait for the annotation to be saved.";
        var target = actionTarget();
        if (target == null) yield "Select an annotation first.";
        boolean done = target.status() == Annotation.Status.DONE;
        if (id.equals("annotations.mark-done") && done) yield "This annotation is already done.";
        if (id.equals("annotations.reopen") && !done) yield "This annotation is already open.";
        yield null;
      }
      case "annotations.copy" -> actionTarget() == null ? "Select an annotation first." : null;
      case "annotations.frame" -> {
        var target = actionTarget();
        if (target == null) yield "Select an annotation first.";
        yield !target.isSpatial() ? "This annotation has no coordinates to frame." : null;
      }
      case "annotations.relink" -> {
        if (site.isDemo()) yield "Recorded annotations are read-only.";
        if (writing) yield "Wait for the annotation to be saved.";
        var target = actionTarget();
        if (target == null) yield "Select an annotation first.";
        if (savingLinks.contains(target.id())) yield "Wait for the annotation to be saved.";
        var place = selectedTarget();
        if (place.isEmpty()) yield "Select the element to link the annotation to.";
        var link = link(target);
        boolean doubted = link instanceof NoteLink.Missing || link instanceof NoteLink.Uncertain;
        if (!doubted && sameTarget(target, place.get(), link))
          yield "The annotation is already on " + place.get().element() + ".";
        yield null;
      }
      default -> null;
    };
  }

  private static boolean sameTarget(Annotation note, Annotations.Target target, NoteLink link) {
    if (!(link instanceof NoteLink.Linked linked)) return sameTarget(note, target);
    var element = linked.element();
    return element.name().equals(target.element())
        && target.file().equals(Optional.of(element.path()))
        && samePart(note, target);
  }

  static boolean sameTarget(Annotation note, Annotations.Target target) {
    return note.element().equals(Optional.of(target.element()))
        && note.file().equals(target.file())
        && samePart(note, target);
  }

  private static boolean samePart(Annotation note, Annotations.Target target) {
    return target.part().isEmpty()
        || note.memberAddress()
            .map(Annotation.MemberAddress::part)
            .equals(target.part().map(Annotation.MemberAddress::part));
  }

  public void run(String id) {
    switch (id) {
      case "annotations.refresh" -> refresh();
      case "scene.toggle-annotations" -> {
        layer.setVisible(!layer.isVisible());
        scene.annotationCanvas().notesChanged();
      }
      case "annotations.toggle-through-terrain" ->
          layer.setThroughTerrain(!layer.isThroughTerrain());
      case "annotations.add-at" -> {
        scene.annotationCanvas().cancel();
        addPrompt.accept(addForm(new JTextArea(4, 24)));
      }
      case "annotations.add-by-click" -> {
        var canvas = scene.annotationCanvas();
        if (canvas.isActive() && !canvas.isBoxMode()) canvas.cancel();
        else canvas.start(false);
      }
      case "annotations.add-box" -> {
        var canvas = scene.annotationCanvas();
        if (canvas.isActive() && canvas.isBoxMode()) canvas.cancel();
        else canvas.start(true);
      }
      case "annotations.copy" -> copy(actionTarget());
      case "annotations.frame" -> frame(actionTarget());
      case "annotations.edit" -> {
        scene.annotationCanvas().cancel();
        promptEdit(Objects.requireNonNull(actionTarget()));
      }
      case "annotations.relink" -> {
        var target = Objects.requireNonNull(actionTarget());
        var place = selectedTarget().orElseThrow();
        perform(
            id, "Annotation linked to " + place.label() + ".", () -> storage.relink(target, place));
      }
      case "annotations.remove" -> {
        var target = Objects.requireNonNull(actionTarget());
        perform(id, "Annotation removed.", () -> storage.remove(target));
      }
      case "annotations.mark-done", "annotations.reopen" -> {
        var target = Objects.requireNonNull(actionTarget());
        var done = id.equals("annotations.mark-done");
        perform(
            id,
            done ? "Annotation marked done." : "Annotation reopened.",
            () ->
                storage.setStatus(target, done ? Annotation.Status.DONE : Annotation.Status.OPEN));
      }
      default -> throw new IllegalArgumentException("Unknown annotation action: " + id);
    }
    refreshButtons();
  }

  private void frame(@Nullable Annotation annotation) {
    if (closed || annotation == null) return;
    if (annotation.at().isPresent()) {
      var at = annotation.at().get();
      scene.goTo(new Coordinates(at.x(), (double) at.y(), at.z()));
    } else if (annotation.box().isPresent()) {
      scene.frameAnnotationBox(annotation.box().get());
    }
  }

  private void copy(@Nullable Annotation annotation) {
    if (closed || annotation == null) return;
    try {
      Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new StringSelection(copyText(annotation)), null);
      actions.status("Annotation copied.");
    } catch (HeadlessException | IllegalStateException unavailable) {
      ProblemDetails.show(
          this,
          "Copy annotation",
          "Studio couldn’t copy the annotation.",
          null,
          unavailable.toString(),
          "annotations.copy",
          () -> copy(annotation));
    }
  }

  private Optional<Annotations.Target> selectedTarget() {
    return links.target(selection.get(), settledDesign.get());
  }

  private Optional<Annotations.Target> targetForCanvas(Optional<String> pickedElement) {
    if (pickedElement.isEmpty()) return Optional.empty();
    var name = pickedElement.get();
    var current = selectedTarget();
    if (current.isPresent() && current.get().element().equals(name)) return current;
    var match =
        settledDesign
            .get()
            .flatMap(elements ->
                elements.stream().filter(element -> element.name().equals(name)).findFirst());
    return links.target(
        Optional.of(
            new Annotations.Target(
                name,
                match.map(LanguageServer.Element::path),
                Optional.empty(),
                match.map(LanguageServer.Element::kind))),
        settledDesign.get());
  }

  private final class CanvasHost implements AnnotationCanvas.Host {
    @Override
    public List<Annotation> notes() {
      return notes;
    }

    @Override
    public boolean visible() {
      return layer.isVisible();
    }

    @Override
    public @Nullable String selectedId() {
      var selected = selectedNote();
      return selected == null ? null : selected.id();
    }

    @Override
    public boolean canEdit() {
      return !closed && !site.isDemo() && !writing && held.get() == null;
    }

    @Override
    public Optional<AnnotationCanvas.DesignPick> pickDesignCell(Ray ray) {
      return designPicker.apply(ray);
    }

    @Override
    public String targetLabel(Optional<String> pickedElement) {
      return targetForCanvas(pickedElement).map(Annotations.Target::label).orElse("");
    }

    @Override
    public String linkText(Annotation note) {
      return AnnotationsPanel.this.linkText(note);
    }

    @Override
    public void select(String id) {
      refreshingList = true;
      try {
        AnnotationsPanel.this.select(id);
      } finally {
        refreshingList = false;
      }
      refreshButtons();
      scene.annotationCanvas().notesChanged();
    }

    @Override
    public void openCoordinatesForm() {
      actions.run("annotations.add-at");
    }

    @Override
    public CompletableFuture<?> saveNewPoint(
        Annotation.Position at, String note, boolean keepTarget, Optional<String> pickedElement) {
      var place =
          keepTarget ? targetForCanvas(pickedElement) : Optional.<Annotations.Target>empty();
      return addAt(at, note, place)
          .thenAccept(saved -> SwingUtilities.invokeLater(() -> select(saved.id())));
    }

    @Override
    public CompletableFuture<?> saveNewBox(
        Annotation.Box box, String note, boolean keepTarget, Optional<String> pickedElement) {
      var place =
          keepTarget ? targetForCanvas(pickedElement) : Optional.<Annotations.Target>empty();
      return addBox(box, note, place)
          .thenAccept(saved -> SwingUtilities.invokeLater(() -> select(saved.id())));
    }

    @Override
    public CompletableFuture<?> saveEdit(
        Annotation original,
        Optional<Annotation.Position> at,
        Optional<Annotation.Box> box,
        String note) {
      return change(
          "Edit annotation", "Annotation updated.", () -> storage.edit(original, at, box, note));
    }

    @Override
    public void toggleDone(Annotation note) {
      boolean done = note.status() != Annotation.Status.DONE;
      String id = done ? "annotations.mark-done" : "annotations.reopen";
      perform(
          id,
          done ? "Annotation marked done." : "Annotation reopened.",
          () -> storage.setStatus(note, done ? Annotation.Status.DONE : Annotation.Status.OPEN));
    }

    @Override
    public void copy(Annotation note) {
      AnnotationsPanel.this.copy(note);
    }

    @Override
    public void remove(Annotation note) {
      perform("annotations.remove", "Annotation removed.", () -> storage.remove(note));
    }

    @Override
    public void stateChanged() {
      refreshButtons();
    }
  }

  DialogScaffold addForm(JTextArea note) {
    // Keep the address and the starting coordinates together for the lifetime of the draft.
    var place = selectedTarget();
    var part = place.flatMap(Annotations.Target::part).map(Annotation.MemberAddress::part);
    var shape = part.flatMap(addressedShape);
    if (shape.filter(ElementShapes.Shape::horizontalPath).isPresent())
      return pathForm(place.orElseThrow(), part.orElseThrow(), shape.orElseThrow(), note);

    var defaultAt = shape.flatMap(AnnotationsPanel::shapePosition);
    var fields = coordinateFields(defaultAt.orElseGet(this::cameraPosition));
    return annotationForm(fields, note, place, null, defaultAt.isEmpty());
  }

  private DialogScaffold pathForm(
      Annotations.Target place, ShapeId part, ElementShapes.Shape shape, JTextArea note) {
    var points = ((MemberValue.PositionsValue) shape.value()).points();
    var point =
        points.isEmpty() ? null : points.get(pathPointIndex(shape.id(), part, points.size()));
    var height = scene.footprintHeight(shape);
    var y = new JTextField(height.isPresent() ? Long.toString(height.getAsLong()) : "");
    var fields =
        List.of(
            new JTextField(point == null ? "" : Long.toString(point.x())),
            y,
            new JTextField(point == null ? "" : Long.toString(point.z())));
    var form = annotationForm(fields, note, Optional.of(place), null, point == null);
    if (height.isEmpty()) {
      var instruction = point == null ? "Enter coordinates for the note." : "Enter Y for the note.";
      form.intro(place.label() + ". Saved ground height is unavailable. " + instruction);
      if (point != null) form.initialFocus(y);
    }
    return form;
  }

  private static int pathPointIndex(ShapeId path, ShapeId part, int size) {
    // A point row addresses the sequence's point. A level or a whole path uses the first point.
    return path.row() == -1
            && path.member().equals(part.member())
            && part.field() == null
            && part.row() >= 0
            && part.row() < size
        ? part.row()
        : 0;
  }

  private Annotation.Position cameraPosition() {
    var camera = scene.camera();
    return new Annotation.Position(
        (int) Math.floor(camera.x()), (int) Math.floor(camera.y()), (int) Math.floor(camera.z()));
  }

  static Optional<Annotation.Position> shapePosition(ElementShapes.Shape shape) {
    if (shape.horizontalPath()) return Optional.empty();
    try {
      if (shape.value() instanceof MemberValue.BoxValue box) {
        var min = box.span().min();
        var max = box.span().max();
        return Optional.of(
            new Annotation.Position(
                Math.toIntExact((min.x() & max.x()) + ((min.x() ^ max.x()) >> 1)),
                Math.toIntExact(
                    shape.footprint() && shape.hasFootprintLevel()
                        ? Math.max(
                            min.y(), Math.min(max.y(), (long) Math.floor(shape.footprintY())))
                        : max.y()),
                Math.toIntExact((min.z() & max.z()) + ((min.z() ^ max.z()) >> 1))));
      }
      if (shape.value() instanceof MemberValue.PositionsValue points
          && !points.points().isEmpty()) {
        var point = points.points().getFirst();
        return Optional.of(
            new Annotation.Position(
                Math.toIntExact(point.x()),
                Math.toIntExact(point.y()),
                Math.toIntExact(point.z())));
      }
    } catch (ArithmeticException outOfRange) {
      return Optional.empty();
    }
    return Optional.empty();
  }

  private void promptEdit(Annotation original) {
    editForm(original, new JTextArea(original.note(), 4, 24)).showModal(this, "Edit annotation");
  }

  DialogScaffold editForm(Annotation original, JTextArea note) {
    List<JTextField> fields;
    if (original.box().isPresent()) fields = boxFields(original.box().get());
    else if (original.at().isPresent()) fields = coordinateFields(original.at().get());
    else fields = List.of();
    return annotationForm(fields, note, Optional.empty(), original, false);
  }

  private static List<JTextField> coordinateFields(Annotation.Position at) {
    return List.of(
        new JTextField(Integer.toString(at.x())),
        new JTextField(Integer.toString(at.y())),
        new JTextField(Integer.toString(at.z())));
  }

  private static List<JTextField> boxFields(Annotation.Box box) {
    return List.of(
        new JTextField(Integer.toString(box.min().x())),
        new JTextField(Integer.toString(box.min().y())),
        new JTextField(Integer.toString(box.min().z())),
        new JTextField(Integer.toString(box.max().x())),
        new JTextField(Integer.toString(box.max().y())),
        new JTextField(Integer.toString(box.max().z())));
  }

  DialogScaffold annotationForm(
      List<JTextField> coordinates,
      JTextArea note,
      Optional<Annotations.Target> place,
      @Nullable Annotation original,
      boolean freeLocation) {
    var address =
        original == null
            ? place.map(Annotations.Target::label).orElse("")
            : original.addressLabel();
    return new AnnotationForm(
            coordinates,
            note,
            original != null,
            address,
            freeLocation,
            () -> !closed,
            draft -> saveAnnotation(draft, original, place))
        .scaffold();
  }

  private CompletableFuture<?> saveAnnotation(
      AnnotationForm.Draft draft,
      @Nullable Annotation original,
      Optional<Annotations.Target> place) {
    if (original == null) {
      if (draft.box().isPresent()) return addBox(draft.box().get(), draft.text().strip(), place);
      return addAt(draft.position().orElseThrow(), draft.text().strip(), place);
    }
    // Saving unchanged text must preserve whitespace from the existing annotation.
    var text = draft.text().equals(original.note()) ? original.note() : draft.text().strip();
    return change(
        "Edit annotation",
        "Annotation updated.",
        () -> storage.edit(original, draft.position(), draft.box(), text));
  }

  public static String copyText(Annotation note) {
    if (note.at().isPresent()) {
      var at = note.at().get();
      return at.x() + " " + at.y() + " " + at.z() + ": " + note.note();
    }
    if (note.box().isPresent()) {
      return note.box().get().copyRange() + ": " + note.note();
    }
    return note.note();
  }

  CompletableFuture<Annotation> addAt(Annotation.Position at, String note) {
    return addAt(at, note, selectedTarget());
  }

  CompletableFuture<Annotation> addBox(Annotation.Box box, String note) {
    return addBox(box, note, selectedTarget());
  }

  private CompletableFuture<Annotation> addAt(
      Annotation.Position at, String note, Optional<Annotations.Target> place) {
    return change("Add annotation", "Annotation added.", () -> storage.appendAt(at, note, place))
        .thenApply(Annotations.NoteChange::note);
  }

  private CompletableFuture<Annotation> addBox(
      Annotation.Box box, String note, Optional<Annotations.Target> place) {
    return change("Add annotation", "Annotation added.", () -> storage.appendBox(box, note, place))
        .thenApply(Annotations.NoteChange::note);
  }

  private CompletableFuture<Annotations.NoteChange> change(
      String name, String outcome, Save<Annotations.NoteChange> operation) {
    return write(operation)
        .thenApply(change -> {
          if (!closed && change.changed()) {
            history.accept(
                name,
                (redo, discard, complete) ->
                    write(
                            () -> {
                              change.replay(redo);
                              return null;
                            })
                        .whenComplete((saved, failure) ->
                            complete.accept(failure == null ? null : undoFailure(redo, failure))));
            actions.status(outcome + " " + Actions.designUndoHint());
          }
          return change;
        });
  }

  private static String undoFailure(boolean redo, Throwable failure) {
    if (failure instanceof Annotations.Conflict && failure.getMessage() != null)
      return failure.getMessage();
    return "Studio couldn’t "
        + (redo ? "redo" : "undo")
        + " the annotation change. Check the annotations file.";
  }

  private void perform(String id, String outcome, Save<Annotations.NoteChange> operation) {
    if (closed || writing) return;
    var title = Actions.get(id).name();
    change(title, outcome, operation)
        .whenComplete((saved, failure) -> {
          if (closed) return;
          if (failure == null) {
            if (id.equals("annotations.relink")) {
              var noteId = saved.note().id();
              links.relinked(noteId);
              observed.remove(noteId);
              elementsChanged();
            }
            return;
          }
          var said = NewerWorld.words(failure, "Studio couldn’t save the annotation change.", null);
          ProblemDetails.show(
              this,
              title,
              said.headline(),
              said.reason(),
              failure.toString(),
              id,
              said.again() ? () -> perform(id, outcome, operation) : null);
        });
  }

  @FunctionalInterface
  private interface Save<T extends @Nullable Object> {
    T run() throws IOException;
  }

  private <T extends @Nullable Object> CompletableFuture<T> write(Save<T> save) {
    var result = new CompletableFuture<T>();
    var waiting = held.get();
    if (closed || site.isDemo() || writing || waiting != null) {
      var reason = waiting != null ? waiting : "Annotations cannot be saved now.";
      result.completeExceptionally(new IllegalStateException(reason));
      return result;
    }
    writing = true;
    refreshButtons();
    worker.execute(() -> {
      try {
        var saved = save.run();
        load(null);
        SwingUtilities.invokeLater(() -> {
          if (!closed) {
            writing = false;
            refreshButtons();
          }
          result.complete(saved);
        });
      } catch (IOException failure) {
        SwingUtilities.invokeLater(() -> {
          if (!closed) {
            writing = false;
            refreshButtons();
          }
          result.completeExceptionally(failure);
        });
      }
    });
    return result;
  }

  CompletableFuture<List<Annotation>> refresh() {
    var result = new CompletableFuture<List<Annotation>>();
    if (closed) result.completeExceptionally(new IllegalStateException("This site is closed."));
    else worker.execute(() -> load(result));
    return result;
  }

  /// Holds the file worker until `release` completes, so a test can put a change between a note's
  /// judgement and its mark.
  void holdWorkerForTest(CompletableFuture<Void> release) {
    worker.execute(release::join);
  }

  /// Keeps the selected note across the new list, then tells the listeners.
  private void replaceNotes(List<Annotation> next) {
    if (notes.equals(next)) return;
    var selected = list.getSelectedValue();
    notes = next;
    refreshingList = true;
    try {
      noteModel.show(next);
      if (selected != null) select(selected.id());
    } finally {
      refreshingList = false;
    }
    layer.show(next);
    scene.annotationCanvas().notesChanged();
    for (var listener : notesChanged) listener.run();
  }

  private void load(@Nullable CompletableFuture<List<Annotation>> result) {
    try {
      Annotations.Notes read;
      if (site.isDemo()) {
        // A recorded site's folder sits two levels below the folder that holds the recordings.
        var recordings = Objects.requireNonNull(site.root().getParent()).getParent();
        var recording =
            Objects.requireNonNull(recordings)
                .resolve("annotations")
                .resolve(site.name() + ".json");
        read = Annotations.parseNotes(Files.readString(recording));
      } else read = storage.readNotes();
      var next = read.annotations();
      var local = doubts.read(read);
      SwingUtilities.invokeLater(() -> {
        if (!closed) {
          loading = false;
          recorded = read;
          remembered = local;
          replaceNotes(next);
          rememberLinks();
          list.repaint();
          cards.show(content, next.isEmpty() ? "empty" : "notes");
          showListActions(!next.isEmpty());
          empty.setText(EMPTY_TEXT);
          emptyTitle.setText("No annotations yet");
          emptyAction = "annotations.add-by-click";
          emptyFix.setText("Annotate on canvas");
          var count = next.size();
          String text = count == 0 ? "" : count + (count == 1 ? " annotation" : " annotations");
          notice.setText(site.isDemo() && count > 0 ? text + " (recorded)" : text);
          notice.setToolTipText(null);
          readDetails.setVisible(false);
          readDetails.removeAll();
          refreshButtons();
          changed.run();
        }
        if (result != null) result.complete(next);
      });
    } catch (IOException failure) {
      SwingUtilities.invokeLater(() -> {
        if (!closed) {
          loading = false;
          emptyTitle.setText("Studio couldn’t read annotations");
          empty.setText("Check the annotations file.");
          empty.setToolTipText(storage.file().toString());
          emptyAction = "annotations.refresh";
          emptyFix.setText("Retry");
          cards.show(content, "empty");
          showListActions(false);
          notice.setText("");
          notice.setToolTipText(null);
          if (!readDetails.isVisible()) {
            readDetails.add(ProblemDetails.disclosure("annotationReadDetails", failure.toString()));
            readDetails.setVisible(true);
          }
          refreshButtons();
          changed.run();
        }
        if (result != null) result.completeExceptionally(failure);
      });
    }
  }

  private void refreshButtons() {
    var emptyReason = unavailableReason(emptyAction);
    emptyFix.setEnabled(!closed && emptyReason == null);
    emptyFix.setToolTipText(emptyReason);
    emptyFix.getAccessibleContext().setAccessibleDescription(emptyReason);
    var canvas = scene.annotationCanvas();
    boolean pointActive = canvas.isActive() && !canvas.isBoxMode();
    boolean boxActive = canvas.isActive() && canvas.isBoxMode();
    var annotate = button("annotations.add-by-click");
    var pointLabel = pointActive ? "Cancel annotating" : "Annotate on canvas";
    annotate.getAccessibleContext().setAccessibleName(pointLabel);
    annotate.setSelected(pointActive);
    var box = button("annotations.add-box");
    var boxLabel = boxActive ? "Cancel box annotation" : "Annotate box on canvas";
    box.getAccessibleContext().setAccessibleName(boxLabel);
    box.setSelected(boxActive);
    var noteReason = selectedNote() == null ? "Select an annotation first." : null;
    noteActions.setEnabled(!closed && noteReason == null);
    noteActions.setToolTipText(
        noteReason == null ? "Annotation actions" : "Annotation actions. " + noteReason);
    noteActions.getAccessibleContext().setAccessibleDescription(noteReason);
    buttons.forEach((id, button) -> {
      var reason = unavailableReason(id);
      button.setEnabled(!closed && reason == null);
      var name = button.getAccessibleContext().getAccessibleName();
      button.setToolTipText(
          button.getIcon() == null ? reason : reason == null ? name : name + ". " + reason);
      button.getAccessibleContext().setAccessibleDescription(reason);
    });
  }

  /// Includes association changes already queued when the window closed.
  public CompletableFuture<Void> writerShutdown() {
    return drained.copy();
  }

  @Override
  public void close() {
    closed = true;
    notesChanged.clear();
    scene.annotationCanvas().cancel();
    // Finish queued annotation saves, including a recorded missing association, before stopping.
    worker.shutdown();
  }

  private static final class NoteModel extends AbstractListModel<Annotation> {
    private List<Annotation> rows = List.of();

    @Override
    public int getSize() {
      return rows.size();
    }

    @Override
    public Annotation getElementAt(int index) {
      return rows.get(index);
    }

    void show(List<Annotation> next) {
      int previousSize = rows.size();
      rows = List.of();
      if (previousSize > 0) fireIntervalRemoved(this, 0, previousSize - 1);
      rows = next;
      if (!rows.isEmpty()) fireIntervalAdded(this, 0, rows.size() - 1);
    }

    void resized() {
      // JList caches variable row heights until its model changes, even when wrapping gets wider.
      if (!rows.isEmpty()) fireContentsChanged(this, 0, rows.size() - 1);
    }
  }

  private static final class NoteRenderer extends StudioPanel
      implements ListCellRenderer<Annotation> {
    private final JTextArea text = new JTextArea();
    private final JLabel coordinates = Ui.small("", "text-secondary");
    private final JLabel context = Ui.small("", "text-secondary");
    private final JLabel address = Ui.small("", "text-secondary");
    private final JPanel coordinatesAndStatus =
        Ui.row(StudioTheme.px("space-8"), context, coordinates);
    private final JPanel metadata =
        Ui.column(StudioTheme.px("space-2"), coordinatesAndStatus, address);
    private int contentWidth;
    private boolean selected;
    private boolean focused;
    private final Function<Annotation, String> linkText;

    NoteRenderer(Function<Annotation, String> linkText) {
      this.linkText = linkText;
      super(new BorderLayout(0, StudioTheme.px("space-2")));
      int vertical = StudioTheme.px("space-6");
      int horizontal = StudioTheme.px("space-4") + StudioTheme.px("space-8");
      setBorder(Ui.pad(vertical, horizontal, vertical, horizontal));
      setOpaque(false);
      text.setFont(StudioTheme.font("ui-body"));
      text.setLineWrap(true);
      text.setWrapStyleWord(true);
      text.setOpaque(false);
      text.setBorder(null);
      text.setMargin(new Insets(0, 0, 0, 0));
      text.setEditable(false);
      add(text, BorderLayout.CENTER);
      coordinates.setFont(StudioTheme.font("code-small"));
      add(metadata, BorderLayout.SOUTH);
    }

    @Override
    public Component getListCellRendererComponent(
        JList<? extends Annotation> owner,
        Annotation note,
        int index,
        boolean selected,
        boolean focus) {
      text.setText(note.note());
      this.selected = selected;
      focused = focus || owner.hasFocus();
      contentWidth = Math.max(1, owner.getWidth() - getInsets().left - getInsets().right);
      coordinates.setText(note.locationLabel());
      coordinates.setVisible(note.isSpatial());
      context.setText(
          (note.status() == Annotation.Status.DONE ? "Done" : "Open")
              + note.box().map(box -> " · Box " + box.sizeLabel()).orElse("")
              + (note.proposal().isPresent() ? " · Review comment" : ""));
      address.setText(linkText.apply(note));
      address.setVisible(!address.getText().isEmpty());
      getAccessibleContext().setAccessibleName(note.note());
      getAccessibleContext()
          .setAccessibleDescription(
              (address.isVisible() ? address.getText() + ". " : "")
                  + (coordinates.isVisible() ? coordinates.getText() + ". " : "")
                  + context.getText());
      text.setForeground(
          StudioTheme.color(
              note.status() == Annotation.Status.DONE ? "text-muted" : "text-primary"));
      context.setForeground(StudioTheme.color("text-secondary"));
      return this;
    }

    @Override
    public Dimension getPreferredSize() {
      // Measure the wrapped view, not JTextArea's previous renderer height. Otherwise a row's
      // recycled size can push its metadata far below the note.
      var view = text.getUI().getRootView(text);
      view.setSize(contentWidth, 0);
      var insets = getInsets();
      return new Dimension(
          contentWidth + insets.left + insets.right,
          (int) Math.ceil(view.getPreferredSpan(View.Y_AXIS))
              + metadata.getPreferredSize().height
              + ((BorderLayout) getLayout()).getVgap()
              + insets.top
              + insets.bottom);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (selected) ListRows.paintSelection(graphics, getWidth(), getHeight(), focused);
    }

    @Override
    protected void paintChildren(Graphics graphics) {
      // CellRendererPane can paint without a native validation pass, including screenshots.
      doLayout();
      metadata.doLayout();
      coordinatesAndStatus.doLayout();
      super.paintChildren(graphics);
    }
  }
}
