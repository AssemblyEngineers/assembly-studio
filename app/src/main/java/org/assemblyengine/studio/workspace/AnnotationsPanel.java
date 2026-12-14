package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.AbstractListModel;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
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
import javax.swing.text.View;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.AnnotationLayer;
import org.assemblyengine.studio.view3d.Coordinates;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.View3dPane;

/// The working notes beside the Inspector, with one serial background owner for file reads and
/// merge writes. Polling also sees replacements made by an agent, not just in-place edits.
final class AnnotationsPanel extends StudioPanel implements AutoCloseable {
  private static final String EMPTY_TEXT = "Add a note for this site.";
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
        public String getToolTipText(MouseEvent event) {
          int index = locationToIndex(event.getPoint());
          if (index < 0 || !getCellBounds(index, index).contains(event.getPoint())) return null;
          var address = noteModel.getElementAt(index).addressLabel();
          return address.isEmpty() ? null : address;
        }
      };
  private final JLabel notice = Ui.small("Loading annotations...", "text-secondary");
  private final JPanel readDetails = new StudioPanel(new BorderLayout());
  private final JPanel pickNotice = new StudioPanel(new BorderLayout());
  private final CardLayout cards = new CardLayout();
  private final JPanel content = new StudioPanel(cards);
  private final JLabel empty = Ui.small(EMPTY_TEXT, "text-secondary");
  private final JLabel emptyTitle = Ui.heading("No annotations yet");
  private final JButton emptyFix = Buttons.secondary("Add annotation…", Buttons.Height.COMPACT);
  private String emptyAction = "annotations.add-at";
  private final Map<String, JButton> buttons = new LinkedHashMap<>();
  private final JButton noteActions = iconButton("more", "Annotation actions");
  private final Component addGap = Box.createHorizontalStrut(StudioTheme.px("space-4"));
  private final ScheduledExecutorService worker =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofVirtual().name("studio-annotations").factory());
  private Function<Ray, Optional<Annotation.Position>> picker = ray -> Optional.empty();
  private Consumer<Annotation.Position> addPrompt = this::prompt;
  private Supplier<Optional<Annotations.Target>> selection = Optional::empty;
  // Whether the design still declares an element. A note on one it no longer declares says so and
  // is never moved to another element by its name; the builder links it again.
  private java.util.function.Predicate<String> elementKnown = name -> true;
  private Supplier<Optional<ElementShapes.Shape>> addressedShape = Optional::empty;
  private BiConsumer<String, DesignHistory.Replay> history = (name, replay) -> {};
  private List<Annotation> notes = List.of();
  private final Map<String, Annotation> observedLost = new LinkedHashMap<>();
  private final java.util.Set<String> savingLost = new java.util.HashSet<>();
  private boolean loading = true;
  private Runnable changed = () -> {};
  private boolean writing;
  private boolean refreshingList;
  private boolean addingByClick;
  private String menuTargetId;
  private final KeyEventDispatcher cancelPickOnEscape = this::cancelPickOnEscape;
  private volatile boolean closed;

  AnnotationsPanel(DemoSite site, AnnotationLayer layer, View3dPane scene, ActionContext actions) {
    super(new BorderLayout());
    this.site = site;
    this.layer = layer;
    this.scene = scene;
    this.actions = actions;
    StudioTheme.bg(this, "surface-panel");
    StudioTheme.bg(list, "surface-panel");
    list.setName("annotations-list");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setCellRenderer(new NoteRenderer(this::lost));
    list.setToolTipText("");
    list.addListSelectionListener(event -> {
      if (event.getValueIsAdjusting() || refreshingList) return;
      refreshButtons();
      var selected = list.getSelectedValue();
      if (selected != null)
        selected.at().ifPresent(at -> scene.goTo(new Coordinates(at.x(), (double) at.y(), at.z())));
    });
    installContextMenu();
    var add = Buttons.secondary("Add annotation…", Buttons.Height.COMPACT);
    int padding = StudioTheme.px("space-4");
    add.setMargin(new java.awt.Insets(0, padding, 0, padding));
    var byClick = iconButton("select", "Pick location for annotation…");
    var copy = iconButton("copy", "Copy");
    noteActions.setName("annotations.note-actions");
    noteActions.addActionListener(event -> {
      var target = selectedNote();
      if (target != null) noteMenu(target, false).show(noteActions, 0, noteActions.getHeight());
    });
    bindButton("annotations.add-at", add);
    bindButton("annotations.add-by-click", byClick);
    bindButton("annotations.copy", copy);
    int gap = StudioTheme.px("space-6");
    var body = new StudioPanel(new BorderLayout(0, gap));
    body.setOpaque(false);
    pickNotice.setOpaque(false);
    pickNotice.setVisible(false);
    FocusReturn.install(pickNotice);
    body.add(
        Ui.column(gap, Ui.row(0, add, addGap, byClick, copy, noteActions), pickNotice),
        BorderLayout.NORTH);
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
    scene.onPickClaim(this::claim);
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
              public void actionPerformed(java.awt.event.ActionEvent event) {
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
              public void actionPerformed(java.awt.event.ActionEvent event) {
                actions.run(id);
              }
            });
  }

  JPopupMenu contextMenuAt(Point point) {
    int index = list.locationToIndex(point);
    return index >= 0 && list.getCellBounds(index, index).contains(point)
        ? noteMenu(noteModel.getElementAt(index), true)
        : null;
  }

  private JPopupMenu noteMenu(Annotation target, boolean includeCopy) {
    var menu = new JPopupMenu();
    if (includeCopy) addNoteMenuItem(menu, target, "annotations.copy");
    addNoteMenuItem(menu, target, "annotations.edit");
    addNoteMenuItem(menu, target, "annotations.relink");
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
    item.addActionListener(event -> withMenuTarget(target.id(), () -> actions.run(command)));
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

  private Annotation actionTarget() {
    if (menuTargetId == null) return selectedNote();
    for (var note : notes) if (note.id().equals(menuTargetId)) return note;
    return null;
  }

  private static JButton iconButton(String icon, String name) {
    var button = Buttons.quiet(Icons.get(icon), name, Buttons.Height.COMPACT);
    button.setFocusable(true);
    return button;
  }

  private void showListActions(boolean visible) {
    buttons.get("annotations.add-at").setVisible(visible);
    addGap.setVisible(visible);
    buttons.get("annotations.copy").setVisible(visible);
    noteActions.setVisible(visible);
  }

  private void bindButton(String id, JButton button) {
    button.setName(id);
    button.addActionListener(event -> actions.run(id));
    buttons.put(id, button);
  }

  void picker(Function<Ray, Optional<Annotation.Position>> picker) {
    this.picker = picker;
  }

  void onChanged(Runnable listener) {
    changed = listener;
  }

  void elementKnown(java.util.function.Predicate<String> known) {
    elementKnown = known;
    rememberMissing();
    list.repaint();
    refreshButtons();
  }

  void elementsChanged() {
    rememberMissing();
    list.repaint();
    refreshButtons();
  }

  /// Whether the note names an element the design no longer declares.
  boolean lost(Annotation note) {
    return note.element().isPresent()
        && (note.lostAssociation()
            || observedLost.containsKey(note.id())
            || !elementKnown.test(note.element().get()));
  }

  private void rememberMissing() {
    for (var note : notes) {
      var observed = observedLost.get(note.id());
      if (observed != null
          && (note.lostAssociation()
              || !observed.created().equals(note.created())
              || !observed.proposal().equals(note.proposal())
              || !observed.element().equals(note.element())
              || !observed.file().equals(note.file())
              || !observed.memberAddress().equals(note.memberAddress())))
        observedLost.remove(note.id());
      if (!note.lostAssociation()
          && note.element().isPresent()
          && !elementKnown.test(note.element().get())) observedLost.putIfAbsent(note.id(), note);
    }
    observedLost.keySet().removeIf(id -> notes.stream().noneMatch(note -> note.id().equals(id)));
    if (closed || site.isDemo()) return;
    var missing = observedLost.values().stream().filter(note -> savingLost.add(note.id())).toList();
    if (missing.isEmpty()) return;
    worker.execute(() -> {
      try {
        Annotations.markLost(site.root(), missing);
        load(null);
        SwingUtilities.invokeLater(() -> missing.forEach(note -> savingLost.remove(note.id())));
      } catch (IOException failure) {
        SwingUtilities.invokeLater(() -> {
          missing.forEach(note -> savingLost.remove(note.id()));
          if (!closed)
            actions.status(
                "Studio couldn't save the missing annotation link. Check the annotations file.");
        });
      }
    });
  }

  void selection(Supplier<Optional<Annotations.Target>> supplier) {
    selection = supplier;
  }

  void addressedShape(Supplier<Optional<ElementShapes.Shape>> supplier) {
    addressedShape = supplier;
  }

  void onHistory(BiConsumer<String, DesignHistory.Replay> listener) {
    history = listener;
  }

  boolean saving() {
    return writing;
  }

  void addPromptForTest(Consumer<Annotation.Position> prompt) {
    addPrompt = prompt;
  }

  boolean loading() {
    return loading;
  }

  List<Annotation> notes() {
    return notes;
  }

  Annotation selectedNote() {
    return list.getSelectedValue();
  }

  Runnable onNoteSelection(Runnable listener) {
    javax.swing.event.ListSelectionListener changed =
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

  String unavailableReason(String id) {
    if (closed) return "This site is closed.";
    return switch (id) {
      case "annotations.refresh" -> null;
      case "annotations.add-at", "annotations.add-by-click" ->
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
      case "annotations.relink" -> {
        if (site.isDemo()) yield "Recorded annotations are read-only.";
        if (writing) yield "Wait for the annotation to be saved.";
        var target = actionTarget();
        if (target == null) yield "Select an annotation first.";
        if (savingLost.contains(target.id())) yield "Wait for the annotation to be saved.";
        var place = selection.get();
        if (place.isEmpty()) yield "Select the element to link the annotation to.";
        if (!lost(target) && sameTarget(target, place.get()))
          yield "The annotation is already on " + place.get().element() + ".";
        yield null;
      }
      default -> null;
    };
  }

  static boolean sameTarget(Annotation note, Annotations.Target target) {
    return note.element().equals(Optional.of(target.element()))
        && note.file().equals(target.file())
        && (target.part().isEmpty()
            || note.memberAddress()
                .map(Annotation.MemberAddress::part)
                .equals(target.part().map(Annotation.MemberAddress::part)));
  }

  void run(String id) {
    switch (id) {
      case "annotations.refresh" -> refresh();
      case "scene.toggle-annotations" -> layer.setVisible(!layer.isVisible());
      case "annotations.toggle-through-terrain" ->
          layer.setThroughTerrain(!layer.isThroughTerrain());
      case "annotations.add-at" -> {
        cancelPicking();
        addPrompt.accept(null);
      }
      case "annotations.add-by-click" -> {
        if (addingByClick) cancelPicking();
        else {
          addingByClick = true;
          scene.setMode(org.assemblyengine.studio.view3d.ViewMode.SCENE);
          scene.notice("Click a cell to add an annotation, or press Escape to cancel.");
          KeyboardFocusManager.getCurrentKeyboardFocusManager()
              .addKeyEventDispatcher(cancelPickOnEscape);
        }
      }
      case "annotations.copy" -> copy(actionTarget());
      case "annotations.edit" -> promptEdit(actionTarget());
      case "annotations.relink" -> {
        var target = actionTarget();
        var place = selection.get().orElseThrow();
        perform(
            id,
            "Annotation linked to " + place.label() + ".",
            () -> Annotations.relink(site.root(), target, place));
      }
      case "annotations.remove" -> {
        var target = actionTarget();
        perform(id, "Annotation removed.", () -> Annotations.remove(site.root(), target));
      }
      case "annotations.mark-done", "annotations.reopen" -> {
        var target = actionTarget();
        var done = id.equals("annotations.mark-done");
        perform(
            id,
            done ? "Annotation marked done." : "Annotation reopened.",
            () ->
                Annotations.setStatus(
                    site.root(), target, done ? Annotation.Status.DONE : Annotation.Status.OPEN));
      }
      default -> throw new IllegalArgumentException("Unknown annotation action: " + id);
    }
    refreshButtons();
  }

  private void copy(Annotation annotation) {
    if (closed || annotation == null) return;
    try {
      Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new StringSelection(copyText(annotation)), null);
      actions.status("Annotation copied.");
    } catch (java.awt.HeadlessException | IllegalStateException unavailable) {
      org.assemblyengine.studio.ui.ProblemDetails.show(
          this,
          "Copy annotation",
          "Studio couldn't copy the annotation.",
          null,
          unavailable.toString(),
          "annotations.copy",
          () -> copy(annotation));
    }
  }

  private boolean cancelPickOnEscape(KeyEvent event) {
    var window = SwingUtilities.getWindowAncestor(this);
    if (!addingByClick
        || event.getID() != KeyEvent.KEY_PRESSED
        || event.getKeyCode() != KeyEvent.VK_ESCAPE
        || window == null
        || window != KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow()) {
      return false;
    }
    cancelPicking();
    refreshButtons();
    return true;
  }

  private void cancelPicking() {
    if (!addingByClick) return;
    addingByClick = false;
    pickNotice.setVisible(false);
    pickNotice.removeAll();
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .removeKeyEventDispatcher(cancelPickOnEscape);
    scene.notice(null);
  }

  private boolean claim(Ray ray) {
    if (closed || !addingByClick) return false;
    var picked = picker.apply(ray);
    if (picked.isEmpty()) {
      scene.notice("There's no cell here. Click another cell.");
      if (!pickNotice.isVisible()) {
        var coordinates =
            Buttons.secondary("Add annotation at coordinates…", Buttons.Height.COMPACT);
        coordinates.setActionCommand("annotations.add-at");
        coordinates.addActionListener(event -> actions.run("annotations.add-at"));
        pickNotice.add(
            Ui.column(
                StudioTheme.px("space-4"),
                Prose.small("There's no cell here.", "text-secondary"),
                Ui.row(0, coordinates)));
        pickNotice.setVisible(true);
        revalidate();
      }
      return true;
    }
    cancelPicking();
    refreshButtons();
    addPrompt.accept(picked.get());
    return true;
  }

  private void prompt(Annotation.Position picked) {
    var place = selection.get();
    var defaultAt =
        place.isPresent()
            ? addressedShape.get().flatMap(AnnotationsPanel::shapePosition)
            : Optional.<Annotation.Position>empty();
    var camera = scene.camera();
    var at =
        picked != null
            ? picked
            : defaultAt.orElseGet(() ->
                new Annotation.Position(
                    (int) Math.floor(camera.x()),
                    (int) Math.floor(camera.y()),
                    (int) Math.floor(camera.z())));
    var fields = coordinateFields(at);
    var note = new JTextArea(4, 24);
    annotationForm(
            fields, note, place, null, place.isEmpty() || picked == null && defaultAt.isEmpty())
        .initialFocus(picked == null ? fields.getFirst() : note)
        .showModal(this, "Add annotation");
  }

  static Optional<Annotation.Position> shapePosition(ElementShapes.Shape shape) {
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
    return annotationForm(
        original.at().map(AnnotationsPanel::coordinateFields).orElseGet(List::of),
        note,
        Optional.empty(),
        original,
        false);
  }

  private static List<JTextField> coordinateFields(Annotation.Position at) {
    return List.of(
        new JTextField(Integer.toString(at.x())),
        new JTextField(Integer.toString(at.y())),
        new JTextField(Integer.toString(at.z())));
  }

  DialogScaffold annotationForm(
      List<JTextField> coordinates,
      JTextArea note,
      Optional<Annotations.Target> place,
      Annotation original,
      boolean freeLocation) {
    boolean editing = original != null;
    note.setLineWrap(true);
    note.setWrapStyleWord(true);
    note.getAccessibleContext().setAccessibleName("Annotation note");
    var scroll = new JScrollPane(note);
    outlineNote(scroll, false);
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading(editing ? "Update this note." : "Leave a note at these coordinates.")
            .initialFocus(editing ? note : coordinates.getFirst())
            .closeLabel("Cancel");
    var address =
        editing ? original.addressLabel() : place.map(Annotations.Target::label).orElse("");
    if (freeLocation) {
      scaffold.intro(
          address.isEmpty() ? "Free location." : address + ". Choose a location for this address.");
    } else if (!address.isEmpty()) scaffold.intro(address);
    var axes = List.of("X", "Y", "Z");
    var form = FormLayout.form();
    for (int i = 0; i < coordinates.size(); i++)
      form.field(axes.get(i), coordinates.get(i), "Whole number, for example 64.");
    form.field("Note", scroll, "Describe what needs attention here.");
    int noteRow = coordinates.size();
    form.labelAt(noteRow, 0).setLabelFor(note);
    scaffold.body(form);
    var failureDetails = new StudioPanel(new BorderLayout());
    failureDetails.setOpaque(false);
    failureDetails.setVisible(false);
    form.full(failureDetails);
    var add = scaffold.primary(editing ? "Save changes" : "Add annotation");
    add.setActionCommand(editing ? "annotations.edit" : "annotations.add-at");
    add.addActionListener(event -> {
      if (closed) return;
      var values = new int[coordinates.size()];
      JComponent firstInvalid = null;
      for (int i = 0; i < values.length; i++) {
        var field = coordinates.get(i);
        String error = null;
        try {
          values[i] = Integer.parseInt(field.getText().strip());
        } catch (NumberFormatException invalid) {
          error = "Enter a whole number for " + axes.get(i) + " from -2147483648 to 2147483647.";
          if (firstInvalid == null) firstInvalid = field;
        }
        fieldFeedback(field, form.hintAt(i, 0), "Whole number, for example 64.", error);
      }
      var missingNote = note.getText().isBlank();
      fieldFeedback(
          scroll,
          form.hintAt(noteRow, 0),
          "Describe what needs attention here.",
          missingNote ? "Enter a note." : null);
      outlineNote(scroll, missingNote);
      note.getAccessibleContext().setAccessibleDescription(missingNote ? "Enter a note." : null);
      if (firstInvalid != null || missingNote) {
        (firstInvalid == null ? note : firstInvalid).requestFocusInWindow();
        return;
      }
      add.setEnabled(false);
      scaffold.closeButton().setEnabled(false);
      coordinates.forEach(field -> field.setEnabled(false));
      note.setEditable(false);
      failureDetails.setVisible(false);
      var position =
          coordinates.isEmpty()
              ? Optional.<Annotation.Position>empty()
              : Optional.of(new Annotation.Position(values[0], values[1], values[2]));
      var text =
          editing && note.getText().equals(original.note())
              ? original.note()
              : note.getText().strip();
      (editing
              ? change(
                  "Edit annotation",
                  "Annotation updated.",
                  () -> Annotations.edit(site.root(), original, position, text))
              : addAt(position.orElseThrow(), text, place))
          .whenComplete((saved, failure) -> {
            if (scaffold.dismissed() || closed) return;
            if (failure == null) {
              scaffold.dismiss();
            } else {
              coordinates.forEach(field -> field.setEnabled(true));
              note.setEditable(true);
              add.setText("Retry");
              add.setEnabled(true);
              scaffold.closeButton().setEnabled(true);
              failureDetails.removeAll();
              failureDetails.add(
                  Ui.column(
                      StudioTheme.px("space-4"),
                      Prose.small("Studio couldn't save the annotation.", "danger-text"),
                      org.assemblyengine.studio.ui.ProblemDetails.disclosure(
                          "annotationSaveDetails", failure.toString())));
              failureDetails.setVisible(true);
              scaffold.fit();
            }
          });
    });
    return scaffold;
  }

  private static void fieldFeedback(JComponent field, Prose hint, String example, String error) {
    field.putClientProperty("JComponent.outline", error == null ? null : "error");
    field.getAccessibleContext().setAccessibleDescription(error);
    StudioTheme.fg(hint, error == null ? "text-muted" : "danger-text");
    hint.setText(error == null ? example : error);
  }

  private static void outlineNote(JScrollPane field, boolean invalid) {
    field.setBorder(
        Ui.outline(
            invalid ? "danger-text" : "border-control", StudioTheme.px("stroke-hairline"), true));
  }

  static String copyText(Annotation note) {
    return note.at().map(at -> at.x() + " " + at.y() + " " + at.z() + ": ").orElse("")
        + note.note();
  }

  CompletableFuture<Annotation> addAt(Annotation.Position at, String note) {
    return addAt(at, note, selection.get());
  }

  private CompletableFuture<Annotation> addAt(
      Annotation.Position at, String note, Optional<Annotations.Target> place) {
    return change(
            "Add annotation",
            "Annotation added.",
            () -> Annotations.appendAt(site.root(), at, note, place))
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
                              change.replay(site.root(), redo);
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
    if (failure instanceof Annotations.Conflict) return failure.getMessage();
    return "Studio couldn't "
        + (redo ? "redo" : "undo")
        + " the annotation change. Check the annotations file.";
  }

  private void perform(String id, String outcome, Save<Annotations.NoteChange> operation) {
    if (closed || writing) return;
    var title = Actions.get(id).name();
    change(title, outcome, operation)
        .whenComplete((saved, failure) -> {
          if (!closed && failure != null)
            org.assemblyengine.studio.ui.ProblemDetails.show(
                this,
                title,
                "Studio couldn't save the annotation change.",
                null,
                failure.toString(),
                id,
                () -> perform(id, outcome, operation));
        });
  }

  @FunctionalInterface
  private interface Save<T> {
    T run() throws IOException;
  }

  private <T> CompletableFuture<T> write(Save<T> save) {
    var result = new CompletableFuture<T>();
    if (closed || site.isDemo() || writing) {
      result.completeExceptionally(new IllegalStateException("Annotations cannot be saved now."));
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

  private void load(CompletableFuture<List<Annotation>> result) {
    try {
      List<Annotation> next;
      if (site.isDemo()) {
        var recording =
            site.root()
                .getParent()
                .getParent()
                .resolve("annotations")
                .resolve(site.name() + ".json");
        next = Annotations.parse(Files.readString(recording));
      } else next = Annotations.read(site.root());
      SwingUtilities.invokeLater(() -> {
        if (!closed) {
          loading = false;
          if (!notes.equals(next)) {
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
          }
          rememberMissing();
          cards.show(content, next.isEmpty() ? "empty" : "notes");
          showListActions(!next.isEmpty());
          empty.setText(EMPTY_TEXT);
          emptyTitle.setText("No annotations yet");
          emptyAction = "annotations.add-at";
          emptyFix.setText("Add annotation…");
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
          emptyTitle.setText("Could not read annotations");
          empty.setText("Check the annotations file.");
          empty.setToolTipText(Annotations.file(site.root()).toString());
          emptyAction = "annotations.refresh";
          emptyFix.setText("Retry");
          cards.show(content, "empty");
          showListActions(false);
          notice.setText("");
          notice.setToolTipText(null);
          if (!readDetails.isVisible()) {
            readDetails.add(
                org.assemblyengine.studio.ui.ProblemDetails.disclosure(
                    "annotationReadDetails", failure.toString()));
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
    var byClick = buttons.get("annotations.add-by-click");
    var pickLabel = addingByClick ? "Cancel picking a location" : "Pick location for annotation…";
    byClick.getAccessibleContext().setAccessibleName(pickLabel);
    byClick.setSelected(addingByClick);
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

  @Override
  public void close() {
    closed = true;
    cancelPicking();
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
        Ui.row(StudioTheme.px("space-8"), coordinates, context);
    private final JPanel metadata =
        Ui.column(StudioTheme.px("space-2"), coordinatesAndStatus, address);
    private int contentWidth;
    private boolean selected;
    private boolean focused;
    private final java.util.function.Predicate<Annotation> lostNote;

    NoteRenderer(java.util.function.Predicate<Annotation> lostNote) {
      this.lostNote = lostNote;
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
      text.setMargin(new java.awt.Insets(0, 0, 0, 0));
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
      coordinates.setText(
          note.at().map(at -> "X " + at.x() + "  Y " + at.y() + "  Z " + at.z()).orElse(""));
      coordinates.setVisible(note.at().isPresent());
      context.setText(
          (note.status() == Annotation.Status.DONE ? "Done" : "Open")
              + (note.proposal().isPresent() ? " · Review comment" : ""));
      address.setText(
          lostNote.test(note)
              ? "Was on " + note.addressLabel() + ". Link it to an element again."
              : note.addressLabel());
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
