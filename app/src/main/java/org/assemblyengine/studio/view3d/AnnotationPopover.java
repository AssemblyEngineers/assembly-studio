package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Non-modal inline card anchored to a point or box annotation on the canvas.
///
/// Serves both as the fast canvas composer (for creating or editing a note) and as the reader
/// callout when an existing pin or box is clicked on the canvas.
final class AnnotationPopover extends StudioPanel {
  private static final String COMPOSE = "compose";
  private static final String READ = "read";

  /// Result submitted by the inline composer.
  record Submission(
      Optional<Annotation.Position> at,
      Optional<Annotation.Box> box,
      String note,
      boolean keepTarget) {}

  /// Operations delegated back to the annotations owner.
  interface Actions {
    CompletableFuture<?> saveNew(Submission submission);

    CompletableFuture<?> saveEdit(Annotation original, Submission submission);

    void toggleDone(Annotation note);

    void copy(Annotation note);

    void remove(Annotation note);

    boolean canEdit();

    String linkText(Annotation note);
  }

  private final Actions host;
  private final Runnable dismissed;
  private final Consumer<Optional<Annotation.Position>> previewPoint;
  private final Consumer<Optional<Annotation.Box>> previewBox;
  private final Runnable resized;

  private final CardLayout cards = new CardLayout();
  private final StudioPanel body = new StudioPanel(cards);
  private final StudioPanel composeCard;
  private final StudioPanel readCard;

  // Compose card controls
  private final JLabel composeTitle = Ui.small("", "text-primary");
  private final JLabel composeLocation = Ui.small("", "text-secondary");
  private final JButton toggleBounds = Buttons.quiet("Bounds", Buttons.Height.COMPACT);
  private final StudioPanel targetRow =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
  private final JLabel targetLabel = Ui.small("", "text-secondary");
  private final JButton detachTarget =
      Buttons.quiet(
          Icons.get("close", StudioTheme.px("icon-sm"), "text-secondary"),
          "Detach element",
          Buttons.Height.COMPACT);
  private final StudioPanel boundsPanel =
      new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
  private final JTextField minX = coordinateField("X");
  private final JTextField minY = coordinateField("Y");
  private final JTextField minZ = coordinateField("Z");
  private final JTextField maxX = coordinateField("Max X");
  private final JTextField maxY = coordinateField("Max Y");
  private final JTextField maxZ = coordinateField("Max Z");
  private final StudioPanel maxRow =
      new StudioPanel(new GridLayout(1, 3, StudioTheme.px("space-4"), 0));
  private final JLabel minRowLabel = Ui.small("Point", "text-muted");
  private final JLabel maxRowLabel = Ui.small("Max", "text-muted");
  private final NoteArea noteArea = new NoteArea();
  private final JScrollPane noteScroll = new JScrollPane(noteArea);
  private final Prose error = Prose.small("", "danger-text");
  private final JButton cancelButton = Buttons.quiet("Cancel", Buttons.Height.COMPACT);
  private final JButton saveButton = Buttons.primary("Add note", Buttons.Height.COMPACT);

  // Read card controls
  private final JLabel readHeader = Ui.small("", "text-secondary");
  private final JButton closeRead =
      Buttons.quiet(
          Icons.get("close", StudioTheme.px("icon-sm"), "text-secondary"),
          "Close",
          Buttons.Height.COMPACT);
  private final Prose readText = Prose.of("", "text-primary");
  private final JLabel readCoords = Ui.small("", "text-secondary");
  private final JLabel readLink = Ui.small("", "text-secondary");
  private final JButton editButton = Buttons.secondary("Edit", Buttons.Height.COMPACT);
  private final JButton doneButton = Buttons.quiet("Mark done", Buttons.Height.COMPACT);
  private final JButton copyButton =
      Buttons.quiet(
          Icons.get("copy", StudioTheme.px("icon-sm"), "text-secondary"),
          "Copy",
          Buttons.Height.COMPACT);
  private final JButton removeButton = Buttons.quiet("Remove", Buttons.Height.COMPACT);

  @Nullable private Annotation editing;
  @Nullable private Annotation inspecting;
  private boolean boxMode;
  private boolean hasSpatial = true;
  private boolean keepTarget;
  private boolean saving;
  private boolean updatingFields;
  private String openingNote = "";

  AnnotationPopover(
      Actions host,
      Runnable dismissed,
      Consumer<Optional<Annotation.Position>> previewPoint,
      Consumer<Optional<Annotation.Box>> previewBox,
      Runnable resized) {
    super(new BorderLayout());
    this.host = host;
    this.dismissed = dismissed;
    this.previewPoint = previewPoint;
    this.previewBox = previewBox;
    this.resized = resized;
    setName("annotationCanvasPopover");
    StudioTheme.bg(this, "surface-raised");
    setOpaque(true);
    int pad = StudioTheme.px("space-12");
    setBorder(
        BorderFactory.createCompoundBorder(
            Ui.outline("border-strong", StudioTheme.px("stroke-hairline"), true),
            Ui.pad(pad, pad, pad, pad)));

    body.setOpaque(false);
    composeCard = buildComposeCard();
    readCard = buildReadCard();
    body.add(composeCard, COMPOSE);
    body.add(readCard, READ);
    add(body, BorderLayout.CENTER);
    bindEscape();
    FocusReturn.install(this);
    setVisible(false);
  }

  private StudioPanel buildComposeCard() {
    int gap = StudioTheme.px("space-6");
    composeTitle.setName("annotationPopoverTitle");
    composeLocation.setFont(StudioTheme.font("code-small"));
    composeLocation.setName("annotationPopoverCoords");

    toggleBounds.setName("annotationPopoverBoundsToggle");
    toggleBounds.addActionListener(event -> toggleBoundsVisible());

    var header = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    header.setOpaque(false);
    header.add(composeTitle, BorderLayout.CENTER);
    header.add(toggleBounds, BorderLayout.LINE_END);

    targetRow.setOpaque(false);
    targetLabel.setName("annotationPopoverTarget");
    detachTarget.setName("annotationPopoverDetachTarget");
    detachTarget.setToolTipText("Make this a free-space note");
    detachTarget.addActionListener(event -> {
      keepTarget = false;
      targetRow.setVisible(false);
      notifyResized();
    });
    targetRow.add(targetLabel, BorderLayout.CENTER);
    targetRow.add(detachTarget, BorderLayout.LINE_END);
    targetRow.setVisible(false);

    buildBoundsPanel();

    noteArea.setName("annotationPopoverNote");
    noteArea.getAccessibleContext().setAccessibleName("Annotation note");
    bindNoteKeys();
    noteScroll.setBorder(Ui.outline("border-control", StudioTheme.px("stroke-hairline"), true));
    noteScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

    error.setName("annotationPopoverError");
    error.setVisible(false);

    var hint = Ui.small("Enter saves · Shift+Enter new line", "text-muted");
    hint.setFont(StudioTheme.font("ui-caption"));

    cancelButton.setName("annotationPopoverCancel");
    cancelButton.addActionListener(event -> requestClose());
    saveButton.setName("annotationPopoverSave");
    saveButton.addActionListener(event -> submit());

    var footer = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    footer.setOpaque(false);
    footer.add(hint, BorderLayout.CENTER);
    footer.add(Ui.row(StudioTheme.px("space-4"), cancelButton, saveButton), BorderLayout.LINE_END);

    var top = Ui.column(StudioTheme.px("space-4"), header, composeLocation, targetRow, boundsPanel);
    var bottom = Ui.column(StudioTheme.px("space-4"), error, footer);
    var card = new StudioPanel(new BorderLayout(0, gap));
    card.setOpaque(false);
    card.add(top, BorderLayout.NORTH);
    card.add(noteScroll, BorderLayout.CENTER);
    card.add(bottom, BorderLayout.SOUTH);
    return card;
  }

  private void buildBoundsPanel() {
    boundsPanel.setOpaque(false);
    boundsPanel.setVisible(false);
    int gap = StudioTheme.px("space-4");
    var minGrid = new StudioPanel(new GridLayout(1, 3, gap, 0));
    minGrid.setOpaque(false);
    minGrid.add(labeledAxis("X", minX));
    minGrid.add(labeledAxis("Y", minY));
    minGrid.add(labeledAxis("Z", minZ));

    maxRow.setOpaque(false);
    maxRow.add(labeledAxis("X", maxX));
    maxRow.add(labeledAxis("Y", maxY));
    maxRow.add(labeledAxis("Z", maxZ));

    var minSection = new StudioPanel(new BorderLayout(gap, 0));
    minSection.setOpaque(false);
    minRowLabel.setFont(StudioTheme.font("ui-caption"));
    minSection.add(minRowLabel, BorderLayout.WEST);
    minSection.add(minGrid, BorderLayout.CENTER);

    var maxSection = new StudioPanel(new BorderLayout(gap, 0));
    maxSection.setOpaque(false);
    maxRowLabel.setFont(StudioTheme.font("ui-caption"));
    maxSection.add(maxRowLabel, BorderLayout.WEST);
    maxSection.add(maxRow, BorderLayout.CENTER);

    boundsPanel.add(minSection, BorderLayout.NORTH);
    boundsPanel.add(maxSection, BorderLayout.SOUTH);
    boundsPanel.putClientProperty("maxSection", maxSection);

    DocumentListener live =
        new DocumentListener() {
          @Override
          public void insertUpdate(DocumentEvent e) {
            onBoundsEdited();
          }

          @Override
          public void removeUpdate(DocumentEvent e) {
            onBoundsEdited();
          }

          @Override
          public void changedUpdate(DocumentEvent e) {
            onBoundsEdited();
          }
        };
    for (var field : List.of(minX, minY, minZ, maxX, maxY, maxZ)) {
      field.getDocument().addDocumentListener(live);
      field.addActionListener(event -> submit());
    }
  }

  private static StudioPanel labeledAxis(String axis, JTextField field) {
    var row = new StudioPanel(new BorderLayout(StudioTheme.px("space-2"), 0));
    row.setOpaque(false);
    var label = Ui.small(axis, "text-muted");
    label.setFont(StudioTheme.font("ui-caption"));
    label.setLabelFor(field);
    row.add(label, BorderLayout.WEST);
    row.add(field, BorderLayout.CENTER);
    return row;
  }

  private static JTextField coordinateField(String accessibleName) {
    var field = new JTextField(4);
    field.setFont(StudioTheme.font("numeric"));
    field.getAccessibleContext().setAccessibleName(accessibleName);
    return field;
  }

  private StudioPanel buildReadCard() {
    int gap = StudioTheme.px("space-6");
    readHeader.setName("annotationReadHeader");
    closeRead.setName("annotationReadClose");
    closeRead.addActionListener(event -> closeNow());

    var header = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    header.setOpaque(false);
    header.add(readHeader, BorderLayout.CENTER);
    header.add(closeRead, BorderLayout.LINE_END);

    readText.setName("annotationReadText");
    readCoords.setFont(StudioTheme.font("code-small"));
    readCoords.setName("annotationReadCoords");
    readLink.setName("annotationReadLink");

    editButton.setName("annotationReadEdit");
    editButton.addActionListener(event -> {
      if (inspecting != null && host.canEdit()) openEdit(inspecting);
    });
    doneButton.setName("annotationReadDone");
    doneButton.addActionListener(event -> {
      if (inspecting != null) {
        var note = inspecting;
        closeNow();
        host.toggleDone(note);
      }
    });
    copyButton.setName("annotationReadCopy");
    copyButton.setToolTipText("Copy annotation");
    copyButton.addActionListener(event -> {
      if (inspecting != null) host.copy(inspecting);
    });
    removeButton.setName("annotationReadRemove");
    removeButton.addActionListener(event -> {
      if (inspecting != null) {
        var note = inspecting;
        closeNow();
        host.remove(note);
      }
    });

    var actions =
        Ui.row(
            StudioTheme.px("space-4"),
            editButton,
            doneButton,
            Box.createHorizontalGlue(),
            copyButton,
            removeButton);

    var middle = Ui.column(StudioTheme.px("space-4"), readText, readCoords, readLink);
    var card = new StudioPanel(new BorderLayout(0, gap));
    card.setOpaque(false);
    card.add(header, BorderLayout.NORTH);
    card.add(middle, BorderLayout.CENTER);
    card.add(actions, BorderLayout.SOUTH);
    return card;
  }

  private void bindNoteKeys() {
    var input = noteArea.getInputMap(JComponent.WHEN_FOCUSED);
    var map = noteArea.getActionMap();
    input.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "submit-note");
    input.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.META_DOWN_MASK), "submit-note");
    input.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.CTRL_DOWN_MASK), "submit-note");
    input.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.SHIFT_DOWN_MASK), "insert-break");
    map.put(
        "submit-note",
        new AbstractAction() {
          @Override
          public void actionPerformed(ActionEvent event) {
            submit();
          }
        });
  }

  private void bindEscape() {
    getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "dismiss-popover");
    getActionMap()
        .put(
            "dismiss-popover",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                requestClose();
              }
            });
  }

  /// Opens the inline composer for a new point annotation.
  void openNewPoint(Annotation.Position at, String targetDescription) {
    editing = null;
    inspecting = null;
    boxMode = false;
    hasSpatial = true;
    setCoordinates(at, null);
    prepareCompose("", targetDescription, false);
  }

  /// Opens the inline composer for a new box annotation.
  void openNewBox(Annotation.Box box, String targetDescription) {
    editing = null;
    inspecting = null;
    boxMode = true;
    hasSpatial = true;
    setCoordinates(null, box);
    prepareCompose("", targetDescription, false);
  }

  /// Opens the inline composer to edit an existing annotation.
  void openEdit(Annotation original) {
    editing = original;
    inspecting = null;
    boxMode = original.box().isPresent();
    hasSpatial = original.isSpatial();
    setCoordinates(original.at().orElse(null), original.box().orElse(null));
    prepareCompose(original.note(), original.addressLabel(), true);
  }

  /// Opens the inline reader card for an existing annotation clicked on the canvas.
  void openInspect(Annotation note) {
    editing = null;
    inspecting = note;
    saving = false;
    boolean done = note.status() == Annotation.Status.DONE;
    boolean editable = host.canEdit();
    readHeader.setIcon(
        Icons.get(
            note.box().isPresent() ? "area" : "annotation",
            StudioTheme.px("icon-sm"),
            done ? "text-muted" : "accent-text"));
    String kind = note.box().map(b -> "Box " + b.sizeLabel()).orElse("Point");
    readHeader.setText((done ? "Done" : "Open") + " · " + kind);
    readText.setText(note.note());
    readCoords.setText(note.locationLabel());
    readCoords.setVisible(!readCoords.getText().isEmpty());
    var link = host.linkText(note);
    readLink.setText(link);
    readLink.setVisible(!link.isEmpty());
    editButton.setVisible(editable);
    doneButton.setVisible(editable);
    doneButton.setText(done ? "Reopen" : "Mark done");
    removeButton.setVisible(editable);
    cards.show(body, READ);
    setVisible(true);
    notifyResized();
  }

  private void prepareCompose(String initialNote, String targetDescription, boolean isEditing) {
    saving = false;
    openingNote = initialNote;
    noteArea.setText(initialNote);
    noteArea.setEditable(true);
    noteArea.setCaretPosition(initialNote.length());
    clearError();
    boundsPanel.setVisible(false);
    toggleBounds.setVisible(hasSpatial);
    toggleBounds.setSelected(false);
    toggleBounds.setText(boxMode ? "Bounds" : "Coords");
    keepTarget = !isEditing && targetDescription != null && !targetDescription.isEmpty();
    targetLabel.setText(
        targetDescription == null || targetDescription.isEmpty() ? "" : "On " + targetDescription);
    targetRow.setVisible(targetDescription != null && !targetDescription.isEmpty());
    detachTarget.setVisible(!isEditing);
    saveButton.setText(isEditing ? "Save" : "Add note");
    saveButton.setEnabled(true);
    cancelButton.setEnabled(true);
    enableCoordinateFields(true);
    updateComposeHeader();
    cards.show(body, COMPOSE);
    setVisible(true);
    notifyResized();
    SwingUtilities.invokeLater(noteArea::requestFocusInWindow);
  }

  private void setCoordinates(Annotation.@Nullable Position at, Annotation.@Nullable Box box) {
    updatingFields = true;
    try {
      if (box != null) {
        minX.setText(Integer.toString(box.min().x()));
        minY.setText(Integer.toString(box.min().y()));
        minZ.setText(Integer.toString(box.min().z()));
        maxX.setText(Integer.toString(box.max().x()));
        maxY.setText(Integer.toString(box.max().y()));
        maxZ.setText(Integer.toString(box.max().z()));
      } else if (at != null) {
        minX.setText(Integer.toString(at.x()));
        minY.setText(Integer.toString(at.y()));
        minZ.setText(Integer.toString(at.z()));
      }
      minRowLabel.setText(box != null ? "Min" : "Point");
      var maxSection = (JComponent) boundsPanel.getClientProperty("maxSection");
      if (maxSection != null) maxSection.setVisible(box != null);
    } finally {
      updatingFields = false;
    }
  }

  private void toggleBoundsVisible() {
    boundsPanel.setVisible(!boundsPanel.isVisible());
    toggleBounds.setSelected(boundsPanel.isVisible());
    notifyResized();
    if (boundsPanel.isVisible()) minX.requestFocusInWindow();
    else noteArea.requestFocusInWindow();
  }

  private void onBoundsEdited() {
    if (updatingFields || !hasSpatial) return;
    if (boxMode) {
      var parsed = parseBoxSilent();
      if (parsed != null) {
        previewBox.accept(Optional.of(parsed));
        composeTitle.setText("Box · " + parsed.sizeLabel());
        composeLocation.setText(parsed.coordinatesLabel());
      }
    } else {
      var parsed = parsePointSilent(minX, minY, minZ);
      if (parsed != null) {
        previewPoint.accept(Optional.of(parsed));
        composeLocation.setText("X " + parsed.x() + "  Y " + parsed.y() + "  Z " + parsed.z());
      }
    }
  }

  private void updateComposeHeader() {
    composeTitle.setIcon(
        Icons.get(boxMode ? "area" : "annotation", StudioTheme.px("icon-sm"), "accent-text"));
    if (!hasSpatial) {
      composeTitle.setText("General note");
      composeLocation.setVisible(false);
      return;
    }
    composeLocation.setVisible(true);
    if (boxMode) {
      var box = parseBoxSilent();
      composeTitle.setText(box == null ? "Box" : "Box · " + box.sizeLabel());
      composeLocation.setText(box == null ? "" : box.coordinatesLabel());
    } else {
      var pt = parsePointSilent(minX, minY, minZ);
      composeTitle.setText(editing == null ? "New note" : "Edit note");
      composeLocation.setText(pt == null ? "" : "X " + pt.x() + "  Y " + pt.y() + "  Z " + pt.z());
    }
  }

  private void submit() {
    if (saving || !isVisible() || inspecting != null) return;
    Optional<Annotation.Position> point = Optional.empty();
    Optional<Annotation.Box> box = Optional.empty();
    if (hasSpatial) {
      if (boxMode) {
        var parsed = validateBox();
        if (parsed == null) return;
        box = Optional.of(parsed);
      } else {
        var parsed = validatePoint("Point", minX, minY, minZ);
        if (parsed == null) return;
        point = Optional.of(parsed);
      }
    }
    String raw = noteArea.getText();
    if (raw.isBlank()) {
      showError("Enter a note.");
      noteScroll.setBorder(Ui.outline("danger-text", StudioTheme.px("stroke-hairline"), true));
      noteArea.requestFocusInWindow();
      return;
    }
    clearError();
    String text = editing != null && raw.equals(editing.note()) ? editing.note() : raw.strip();
    saving = true;
    saveButton.setEnabled(false);
    cancelButton.setEnabled(false);
    noteArea.setEditable(false);
    enableCoordinateFields(false);
    var submission = new Submission(point, box, text, keepTarget);
    var future = editing == null ? host.saveNew(submission) : host.saveEdit(editing, submission);
    future.whenComplete(
        (result, failure) -> SwingUtilities.invokeLater(() -> saveFinished(failure)));
  }

  private void saveFinished(@Nullable Throwable failure) {
    saving = false;
    if (!isVisible()) return;
    if (failure == null) {
      closeNow();
      return;
    }
    saveButton.setText("Retry");
    saveButton.setEnabled(true);
    cancelButton.setEnabled(true);
    noteArea.setEditable(true);
    enableCoordinateFields(true);
    showError("Studio couldn’t save the annotation. Try again.");
    notifyResized();
  }

  private Annotation.@Nullable Position validatePoint(
      String prefix, JTextField fx, JTextField fy, JTextField fz) {
    Integer x = parseIntField(prefix + " X", fx);
    if (x == null) return null;
    Integer y = parseIntField(prefix + " Y", fy);
    if (y == null) return null;
    Integer z = parseIntField(prefix + " Z", fz);
    if (z == null) return null;
    return new Annotation.Position(x, y, z);
  }

  private Annotation.@Nullable Box validateBox() {
    var min = validatePoint("Min", minX, minY, minZ);
    if (min == null) return null;
    var max = validatePoint("Max", maxX, maxY, maxZ);
    if (max == null) return null;
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
      boundsPanel.setVisible(true);
      toggleBounds.setSelected(true);
      showError("Min coordinates must not exceed max coordinates.");
      notifyResized();
      minX.requestFocusInWindow();
      return null;
    }
    return new Annotation.Box(min, max);
  }

  private @Nullable Integer parseIntField(String label, JTextField field) {
    var text = field.getText().strip();
    try {
      return Integer.parseInt(text);
    } catch (NumberFormatException invalid) {
      boundsPanel.setVisible(true);
      toggleBounds.setSelected(true);
      showError(String.format(Locale.ROOT, "Enter a whole number for %s.", label));
      notifyResized();
      field.requestFocusInWindow();
      return null;
    }
  }

  private Annotation.@Nullable Position parsePointSilent(
      JTextField fx, JTextField fy, JTextField fz) {
    try {
      return new Annotation.Position(
          Integer.parseInt(fx.getText().strip()),
          Integer.parseInt(fy.getText().strip()),
          Integer.parseInt(fz.getText().strip()));
    } catch (NumberFormatException ignored) {
      return null;
    }
  }

  private Annotation.@Nullable Box parseBoxSilent() {
    var min = parsePointSilent(minX, minY, minZ);
    var max = parsePointSilent(maxX, maxY, maxZ);
    if (min == null || max == null) return null;
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) return null;
    return new Annotation.Box(min, max);
  }

  private void showError(String message) {
    error.setText(message);
    error.setVisible(true);
    notifyResized();
  }

  private void clearError() {
    error.setText("");
    error.setVisible(false);
    noteScroll.setBorder(Ui.outline("border-control", StudioTheme.px("stroke-hairline"), true));
  }

  private void enableCoordinateFields(boolean enabled) {
    for (var field : List.of(minX, minY, minZ, maxX, maxY, maxZ)) field.setEnabled(enabled);
  }

  void requestClose() {
    if (!isVisible() || saving) return;
    if (inspecting == null && !noteArea.getText().equals(openingNote)) {
      var discard = new boolean[1];
      Messages.choicePanel(
              "Discard this note?\nThe text you typed hasn’t been saved.",
              List.of("Discard note"),
              DialogScaffold.Risk.LOCAL_DESTRUCTIVE,
              choice -> discard[0] = choice == 0)
          .showModal(this, "Discard note");
      if (!discard[0]) return;
    }
    closeNow();
  }

  void closeNow() {
    if (!isVisible()) return;
    editing = null;
    inspecting = null;
    saving = false;
    setVisible(false);
    dismissed.run();
  }

  boolean isComposing() {
    return isVisible() && inspecting == null;
  }

  boolean isInspecting(String id) {
    return isVisible() && inspecting != null && inspecting.id().equals(id);
  }

  void refreshInspected(List<Annotation> latest) {
    if (!isVisible() || inspecting == null) return;
    var match =
        latest.stream().filter(note -> note.id().equals(inspecting.id())).findFirst().orElse(null);
    if (match == null) closeNow();
    else openInspect(match);
  }

  Dimension fit(int maxWidth) {
    int target =
        Math.min(
            Math.max(StudioTheme.px("dock-navigation-min-width"), maxWidth),
            StudioTheme.px("dock-properties-width"));
    var insets = getInsets();
    int inner = Math.max(1, target - insets.left - insets.right);
    readText.setWidthHint(inner);
    error.setWidthHint(inner);
    var active = inspecting != null ? readCard : composeCard;
    active.setSize(inner, Math.max(1, active.getPreferredSize().height));
    active.doLayout();
    int height = active.getPreferredSize().height + insets.top + insets.bottom;
    setSize(target, Math.max(1, height));
    doLayout();
    return new Dimension(target, Math.max(1, height));
  }

  private void notifyResized() {
    revalidate();
    resized.run();
    repaint();
  }

  private static final class NoteArea extends JTextArea {
    NoteArea() {
      super(3, 20);
      setLineWrap(true);
      setWrapStyleWord(true);
      setFont(StudioTheme.font("ui-body"));
      StudioTheme.bg(this, "surface-editor");
      StudioTheme.fg(this, "text-primary");
      int pad = StudioTheme.px("space-6");
      setMargin(new Insets(pad, pad, pad, pad));
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (getDocument().getLength() != 0) return;
      graphics.setColor(StudioTheme.color("text-muted"));
      graphics.setFont(getFont());
      var insets = getInsets();
      graphics.drawString(
          "Add a note…", insets.left, insets.top + graphics.getFontMetrics().getAscent());
    }
  }
}
