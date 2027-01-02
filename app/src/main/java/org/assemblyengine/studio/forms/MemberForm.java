package org.assemblyengine.studio.forms;

import static org.assemblyengine.studio.forms.FormGuidance.note;
import static org.assemblyengine.studio.forms.FormGuidance.rowHelp;
import static org.assemblyengine.studio.forms.MemberInputs.suffix;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.artifacts.BlockProperties;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.InspectorGroup;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.kit.BoxField;
import org.assemblyengine.studio.ui.kit.CoordinateField;
import org.assemblyengine.studio.ui.kit.DataFileField;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.jspecify.annotations.Nullable;

/// A declaration-driven form. Exact numbers remain strings; only the Engine prints design text.
public final class MemberForm extends StudioPanel {

  @FunctionalInterface
  public interface Submit {
    /// The input guard prevents replay after the builder has changed the field.
    void change(
        String member,
        Optional<MemberValue> value,
        BooleanSupplier inputCurrent,
        Consumer<Submission> done);
  }

  @FunctionalInterface
  public interface SubmitFirstSettings {
    void write(
        Map<String, MemberValue> values, BooleanSupplier inputCurrent, Consumer<Submission> done);
  }

  /// The client property of a block field that holds the reason the whole form is read-only, which
  /// the pane already shows once above the settings.
  public static final String PANE_READ_ONLY = "memberForm.paneReadOnly";

  /// The token a shape row fills with for its current state, or none.
  private static final String ROW_FILL = "inspector.rowFill";

  /// Marks the component whose rows share one label width.
  private static final String LABEL_GROUP = "memberForm.labelGroup";

  public record Submission(boolean applied, @Nullable String inlineError, boolean waited) {
    public static final Submission APPLIED = new Submission(true, null);
    public static final Submission NOT_APPLIED = new Submission(false, null);

    /// The edit waited for a design check and was then not made.
    public static final Submission NOT_APPLIED_AFTER_WAITING = new Submission(false, null, true);

    public Submission(boolean applied, @Nullable String inlineError) {
      this(applied, inlineError, false);
    }
  }

  /// Candidates and their presentation are installed together before any reference control.
  public record References(
      List<String> elements,
      Map<String, ReferenceList.Reference> details,
      SettingPictures pictures,
      @Nullable BiFunction<Consumer<String>, Runnable, Registration> picker,
      @Nullable DataFiles files,
      Map<String, String> spellings) {
    public References {
      elements = List.copyOf(elements);
      details = Map.copyOf(details);
      spellings = Map.copyOf(spellings);
      Objects.requireNonNull(pictures);
    }

    public References(
        List<String> elements,
        Map<String, ReferenceList.Reference> details,
        SettingPictures pictures,
        @Nullable BiFunction<Consumer<String>, Runnable, Registration> picker,
        @Nullable DataFiles files) {
      this(elements, details, pictures, picker, files, Map.of());
    }

    String designName(String name) {
      return spellings.getOrDefault(name, name);
    }

    String identity(String name) {
      if (name.indexOf('.') >= 0) return name;
      for (var entry : spellings.entrySet())
        if (entry.getValue().equals(name)) return entry.getKey();
      return name;
    }

    public References(List<String> elements) {
      this(elements, Map.of(), SettingPictures.NONE, null, null);
    }

    /// For a form whose settings name no data file.
    public References(
        List<String> elements,
        Map<String, ReferenceList.Reference> details,
        SettingPictures pictures,
        @Nullable BiFunction<Consumer<String>, Runnable, Registration> picker) {
      this(elements, details, pictures, picker, null);
    }
  }

  /// Parts of the element view that affect which controls the first render builds.
  public record ElementControls(
      @Nullable CellControls cells,
      @Nullable JButton readOnlyAction,
      @Nullable ChoiceRepair choiceRepair,
      @Nullable Span siteBounds,
      @Nullable Supplier<String> gripFocusReason,
      @Nullable Consumer<JButton> headerAction,
      @Nullable Consumer<JComponent> selectionStrip,
      EditAvailability edits) {

    /// A form outside the element view has no host controls except an optional read-only action.
    static ElementControls site(@Nullable JButton readOnlyAction) {
      return new ElementControls(
          null, readOnlyAction, null, null, null, null, null, EditAvailability.ALL);
    }
  }

  /// The bound declaration may support setting and removing a value independently.
  @FunctionalInterface
  public interface EditAvailability {
    EditAvailability ALL = (member, remove) -> null;

    @Nullable String unavailable(String member, boolean remove);
  }

  private final List<Member> members;
  private final @Nullable String readOnly;
  private final Submit submit;
  private final Consumer<String> actions;
  private final MemberPresentation.Provider presentation;
  private final ElementShapes shapes;
  private final @Nullable ShapeDrawing drawing;
  private final Predicate<JComponent> requestFocus;
  private @Nullable JComponent givenFocus;
  private final boolean localShapes;
  private final FormValues values;

  /// The current tree's controls. Each render replaces it, so a detached control is never found.
  private RenderedControls controls = new RenderedControls(this);

  private final FieldRefusals refusals;
  private final ShapeAddresses addresses;
  private final FormCommands commands;
  private final EditSubmissions submissions;

  private @Nullable ShapeId lastSelection;
  private @Nullable ShapeId focusedShape;
  private @Nullable ShapeSummary columns;
  private final List<Runnable> drawGates = new ArrayList<>();
  private final List<ElementChoiceRows> elementChoices = new ArrayList<>();
  private boolean picturesWaiting;
  private final FormGuidance guidance = new FormGuidance();
  private Runnable unsubscribe = () -> {};
  private final JPanel body = new StudioPanel(new BorderLayout());

  private Runnable showShapeTab = () -> {};
  private MemberInputs inputs;
  private References references;
  private @Nullable Supplier<String> gripFocusReason;
  private @Nullable Span siteBounds;
  private final @Nullable Consumer<JComponent> mountSelection;
  private @Nullable ShapeId displayedAddress;
  private final RequiredSetup setup;
  private long lastInteraction;
  private final PendingWrite write = new PendingWrite();
  private Runnable inputChanged = () -> {};
  private BooleanSupplier queues = () -> false;
  private final @Nullable JButton readOnlyAction;
  private @Nullable ChoiceRepair choiceRepair;
  private boolean rendering;

  /// The notes under unsaved lists in the current tree, by setting.
  private final Map<String, Prose> draftNotes = new HashMap<>();

  private boolean disposed;
  private @Nullable SettingPicker picker;
  private final @Nullable Consumer<JButton> headerAction;

  private @Nullable InheritedSettingRequest inheritedRequest;
  private boolean inheritedFocusTransferred;
  private @Nullable String requestedFocus;

  public MemberForm(
      List<Member> members,
      List<String> elements,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions) {
    this(members, elements, readOnly, submit, actions, MemberPresentation::fallback, null, null);
  }

  public MemberForm(
      List<Member> members,
      List<String> elements,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      @Nullable ElementShapes shapes,
      @Nullable ShapeDrawing drawing) {
    this(members, elements, readOnly, submit, actions, presentation, shapes, drawing, null);
  }

  /// @param requestFocus optional replacement for AWT focus requests in a test without a window
  public MemberForm(
      List<Member> members,
      List<String> elements,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      @Nullable ElementShapes shapes,
      @Nullable ShapeDrawing drawing,
      @Nullable Consumer<JComponent> requestFocus) {
    this(
        members,
        new References(elements),
        readOnly,
        submit,
        actions,
        presentation,
        shapes,
        drawing,
        requestFocus,
        ElementControls.site(null),
        null,
        List.of(),
        null,
        false);
    initialize(null);
  }

  /// The host controls arrive here, before the first render, so they can be final.
  private MemberForm(
      List<Member> members,
      References references,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      @Nullable ElementShapes shapes,
      @Nullable ShapeDrawing drawing,
      @Nullable Consumer<JComponent> requestFocus,
      ElementControls controls,
      @Nullable Map<String, SettingValue> siteValues,
      List<Member> required,
      @Nullable SubmitFirstSettings create,
      boolean assembly) {
    super(new BorderLayout());
    this.members = members;
    cellControls = controls.cells();
    editAvailability = controls.edits();
    readOnlyAction = controls.readOnlyAction();
    choiceRepair = controls.choiceRepair();
    siteBounds = controls.siteBounds();
    gripFocusReason = controls.gripFocusReason();
    headerAction = controls.headerAction();
    mountSelection = controls.selectionStrip();
    this.references = references;
    this.readOnly = readOnly;
    this.submit = submit;
    this.actions = actions;
    refusals = new FieldRefusals(actions, address -> this.controls.address(address));
    this.presentation = presentation;
    this.drawing = drawing;
    this.requestFocus =
        requestFocus == null
            ? JComponent::requestFocusInWindow
            : target -> {
              requestFocus.accept(target);
              return true;
            };
    values = new FormValues(members, presentation, siteValues, assembly);
    submissions =
        new EditSubmissions(
            submit, values, write, refusals, () -> this.controls, submissionOutcome());
    setup =
        required.isEmpty()
            ? RequiredSetup.NONE
            : new RequiredSetup(required, create, values, write, setupUpdates());
    localShapes = shapes == null;
    this.shapes = shapes == null ? new ElementShapes() : shapes;
    if (localShapes)
      this.shapes.rebuild(
          members, (m, s) -> s ? p(m).singularLabel() : p(m).label(), m -> p(m)::level);
    addresses = new ShapeAddresses(this.shapes, values);
    commands =
        new FormCommands(
            values,
            addresses,
            drawing,
            editAvailability,
            this::canEditValues,
            setup,
            () -> references.elements().stream().map(references::designName).toList(),
            commandEdits());
    inputs = newInputs();
    setName("memberForm");
    setOpaque(false);
    body.setOpaque(false);
    add(Ui.column(StudioTheme.px("space-2"), body, guidance.strip()), BorderLayout.NORTH);
  }

  public static MemberForm elementSettings(
      List<Member> members,
      References references,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      @Nullable ElementShapes shapes,
      @Nullable ShapeDrawing drawing,
      @Nullable Consumer<JComponent> requestFocus,
      ElementControls controls,
      @Nullable MemberForm previous) {
    return elementSettings(
        members,
        references,
        readOnly,
        submit,
        actions,
        presentation,
        shapes,
        drawing,
        requestFocus,
        controls,
        previous,
        false);
  }

  public static MemberForm elementSettings(
      List<Member> members,
      References references,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      @Nullable ElementShapes shapes,
      @Nullable ShapeDrawing drawing,
      @Nullable Consumer<JComponent> requestFocus,
      ElementControls controls,
      @Nullable MemberForm previous,
      boolean assembly) {
    var form =
        new MemberForm(
            members,
            references,
            readOnly,
            submit,
            actions,
            presentation,
            shapes,
            drawing,
            requestFocus,
            controls,
            null,
            List.of(),
            null,
            assembly);
    form.initialize(previous);
    return form;
  }

  /// Install staged values before building the visible tree, then listen for shape changes.
  private void initialize(@Nullable MemberForm previous) {
    if (previous == null) render();
    else restore(previous);
    unsubscribe = shapes.listen(this::shapeChanged);
  }

  /// A new retained reply can rebind this form when its displayed values already match.
  public boolean displays(List<Member> declarations) {
    return !disposed && values.displays(declarations);
  }

  public static MemberForm siteSettings(
      List<Member> members,
      List<String> elements,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      Map<String, SettingValue> effective,
      List<Member> required,
      SubmitFirstSettings create) {
    return siteSettings(
        members,
        new References(elements),
        readOnly,
        submit,
        actions,
        presentation,
        effective,
        required,
        create,
        null,
        null);
  }

  public static MemberForm siteSettings(
      List<Member> members,
      References references,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      Map<String, SettingValue> effective,
      List<Member> required,
      SubmitFirstSettings create,
      @Nullable JButton readOnlyAction,
      @Nullable MemberForm previous) {
    return siteSettings(
        members,
        references,
        readOnly,
        submit,
        actions,
        presentation,
        effective,
        required,
        create,
        readOnlyAction,
        previous,
        false);
  }

  public static MemberForm siteSettings(
      List<Member> members,
      References references,
      @Nullable String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      Map<String, SettingValue> effective,
      List<Member> required,
      SubmitFirstSettings create,
      @Nullable JButton readOnlyAction,
      @Nullable MemberForm previous,
      boolean assembly) {
    var form =
        new MemberForm(
            members,
            references,
            readOnly,
            submit,
            actions,
            presentation,
            null,
            null,
            null,
            ElementControls.site(readOnlyAction),
            effective,
            required,
            create,
            assembly);
    form.initialize(previous);
    return form;
  }

  public record ChoiceRepair(String member, String message, Consumer<String> choose) {}

  /// Repairs one exact invalid source value without enabling edits to the retained settings.
  public void choiceRepair(@Nullable ChoiceRepair repair) {
    if (Objects.equals(choiceRepair, repair)) return;
    choiceRepair = repair;
    render();
  }

  public void onInputChanged(Runnable listener) {
    inputChanged = listener;
  }

  public void onPickReference(
      @Nullable BiFunction<Consumer<String>, Runnable, Registration> picker) {
    references =
        new References(
            references.elements(),
            references.details(),
            references.pictures(),
            picker,
            references.files(),
            references.spellings());
    render();
  }

  /// Finds an extension's pictures for one of this form's element settings, by the setting's name.
  @FunctionalInterface
  public interface SettingPictures {
    SettingPictures NONE = member -> Optional.empty();

    /// The pictures for the setting `member`, or empty when no extension pictures it.
    Optional<Function<String, Optional<Contributions.Picture>>> forSetting(String member);
  }

  /// Reads the extensions' pictures for element settings. A single element setting an extension
  /// pictures is picked from tiles instead of a list; every other setting keeps its list.
  public void pictures(SettingPictures source) {
    references =
        new References(
            references.elements(),
            references.details(),
            source,
            references.picker(),
            references.files(),
            references.spellings());
    render();
  }

  /// Takes an extension's new pictures into the settings showing now, asking the source of
  /// [#pictures(SettingPictures)] again. Tiles are repainted where they are. A setting that changes
  /// between a list and tiles has its own rows built again, which waits while the builder is
  /// choosing in its list or a save is on its way.
  public void refreshPictures() {
    if (disposed) return;
    picturesWaiting = false;
    for (var choice : elementChoices) refreshPictures(choice);
  }

  private void refreshPictures(ElementChoiceRows choice) {
    var images =
        references.elements().isEmpty()
            ? null
            : references.pictures().forSetting(choice.member().name()).orElse(null);
    var control = choice.control();
    if (control instanceof PicturePicker tiles && images != null) tiles.setPictures(images);
    else if (control instanceof PicturePicker == (images == null)) {
      if (write.pending() || control instanceof ReferenceList list && list.choosing())
        picturesWaiting = true;
      else rebuild(choice);
    }
  }

  private void retryPictures() {
    if (picturesWaiting) SwingUtilities.invokeLater(this::refreshPictures);
  }

  private void elementChoice(
      Member m, ShapeId address, Consumer<Consumer<JComponent>> build, Consumer<JComponent> add) {
    var choice = new ElementChoiceRows(m, address, build);
    elementChoices.add(choice);
    choice.build(add);
    followChoosing(choice);
  }

  private void followChoosing(ElementChoiceRows choice) {
    if (choice.control() instanceof ReferenceList list) list.onChosen(this::retryPictures);
  }

  /// Replaces one setting's rows. Focus inside them moves to the new control before the old one
  /// leaves, so the window never picks another owner for it.
  private void rebuild(ElementChoiceRows choice) {
    var owner = rememberedFocus();
    var control = choice.control();
    boolean held = choice.holds(owner);
    var beside =
        owner != null && held && !SwingUtilities.isDescendingFrom(owner, control)
            ? owner.getName()
            : null;
    var refused = refusals.shownAt(choice.address());
    // The rows of a choice hold its list or its tiles.
    int width = Objects.requireNonNull(control).getWidth();
    if (inputs.references.active() == control) inputs.references.clearTarget();
    var view = keptView(choice, owner);
    var parent = choice.parent();
    var old = choice.rebuild(row -> place(row, parent));
    followChoosing(choice);
    if (held) moveFocus(choice, beside);
    old.forEach(parent::remove);
    alignLabelGroup(parent);
    if (refused != null) refusals.showAt(choice.address(), refused);
    refusals.remount(submissions::changeAddress);
    // Tiles take the width of what they replace, so they are first measured with the columns they
    // will have.
    if (choice.control() instanceof PicturePicker tiles) tiles.fitColumns(width);
    parent.revalidate();
    parent.repaint();
    view.run();
  }

  /// A new row lines up as the one it replaces did. A shape's row insets its own fields.
  private static void place(JComponent row, Container parent) {
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    if (!(parent instanceof ShapeRowPanel)) InspectorGroup.inset(row);
  }

  /// The focus owner, or the one a window in the background will return to.
  private @Nullable Component rememberedFocus() {
    var window = SwingUtilities.getWindowAncestor(this);
    return window != null && !window.isFocused() ? window.getMostRecentFocusOwner() : focusOwner();
  }

  private void moveFocus(ElementChoiceRows choice, @Nullable String beside) {
    var target = beside == null ? null : choice.named(beside);
    if (target == null || !target.isEnabled()) target = MemberInputs.landing(choice.control());
    givenFocus = target;
    if (!requestFocus.test(target)) givenFocus = null;
  }

  /// Keeps what the builder is looking at where it is, when the rows that are about to change
  /// height stand above the view or above the focused control in it. Run the result after the
  /// change.
  private Runnable keptView(ElementChoiceRows choice, @Nullable Component owner) {
    var port = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
    if (port == null) return () -> {};
    var page = port.getView();
    var moved = movement(choice, owner, page, port.getViewRect());
    if (moved == null) return () -> {};
    var position = port.getViewPosition();
    return () -> {
      port.getParent().validate();
      int last = Math.max(0, page.getHeight() - port.getExtentSize().height);
      int y = Math.clamp(position.y + moved.getAsInt(), 0, last);
      port.setViewPosition(new Point(position.x, y));
    };
  }

  /// How far the change of rows moves what the builder is looking at, asked once they have been
  /// laid out, or null when it moves nothing in view. A focused control below them answers by its
  /// own place, since rows beside it in another column do not move it.
  private static @Nullable IntSupplier movement(
      ElementChoiceRows choice, @Nullable Component owner, Component page, Rectangle shown) {
    int bottom = SwingUtilities.convertPoint(choice.parent(), 0, 0, page).y + rowsBottom(choice);
    if (owner != null && SwingUtilities.isDescendingFrom(owner, page)) {
      var focused = SwingUtilities.convertRectangle(owner.getParent(), owner.getBounds(), page);
      if (focused.y >= bottom && shown.intersects(focused))
        return () ->
            SwingUtilities.convertPoint(owner.getParent(), owner.getLocation(), page).y - focused.y;
    }
    if (bottom > shown.y) return null;
    int height = choice.height();
    return () -> choice.height() - height;
  }

  private static int rowsBottom(ElementChoiceRows choice) {
    int bottom = 0;
    for (var row : choice.parent().getComponents())
      if (choice.holds(row)) bottom = Math.max(bottom, row.getY() + row.getHeight());
    return bottom;
  }

  private static void alignLabelGroup(Container rows) {
    for (var at = rows; at != null; at = at.getParent()) {
      if (at instanceof JComponent group && group.getClientProperty(LABEL_GROUP) != null) {
        var formRows = new ArrayList<FormRow>();
        collectFormRows(group, formRows);
        FormRow.alignLabels(formRows);
        return;
      }
    }
  }

  public void onUncheckedLevel(Runnable listener) {
    submissions.onUncheckedLevel(listener);
  }

  public void onShapeFocus(Runnable showTab) {
    showShapeTab = showTab;
  }

  public void onGripFocus(Supplier<String> reason) {
    gripFocusReason = reason;
  }

  public boolean showSetting(String name) {
    var member = members.stream().filter(m -> m.name().equals(name)).findFirst().orElse(null);
    if (member == null) return false;
    return revealAddress(new ShapeId(name, -1, null));
  }

  public boolean revealShape(ShapeId id) {
    if (picker == null ? !controls.hasShapeRow(id) : !canRevealPickerShape(id)) return false;
    return revealAddress(id);
  }

  private boolean canRevealPickerShape(ShapeId id) {
    var shape = addresses.geometryAt(id);
    return shape != null && shape.id().equals(id);
  }

  public boolean revealAddress(ShapeId id) {
    var member = values.member(id);
    if (disposed || member == null) return false;
    if (picker != null) render();
    var target = controls.address(id);
    if (target == null) target = controls.focus(id.member());
    // A message can refer to an unset optional setting without writing it.
    if (target == null && member == inlineAdoption) target = controls.adoptSetting();
    if (target == null && canAddSetting(member) && controls.addSetting() != null) {
      showPicker(p(member).label());
      return picker != null;
    }
    if (target == null) return false;
    selectAddress(id);
    focusAfterLayout(target);
    return true;
  }

  /// A tab selection can change before AWT moves focus out of the old form.
  public void cancelInheritedSettingFocus() {
    if (inheritedRequest != null) inheritedRequest.leave();
  }

  public void dispose() {
    disposed = true;
    setup.close();
    if (!inheritedFocusTransferred) cancelInheritedSettingFocus();
    releaseInheritedField();
    inputs.close();
    submissions.close();
    inputChanged.run();
    unsubscribe.run();
  }

  /// Keeps save feedback with its setting, even when this form lays its fields out again.
  public void saveProgress(String member, EditSaveProgress progress) {
    submissions.cancelWith(
        member,
        progress.awaitingPrint() && !disposed ? () -> actions.accept("design.cancel-save") : null);
    refusals.progress(disposed ? null : member, progress, submissions.changeAddress(member));
  }

  /// @param queues whether the host takes another edit while it holds one for a design check
  public void queuesEdits(BooleanSupplier queues) {
    this.queues = queues;
  }

  public long lastInteraction() {
    return lastInteraction;
  }

  public void onHelp(Consumer<String> listener) {
    guidance.showIn(listener);
  }

  /// Every help line hovering or focusing a row of this form can show, so the host can keep room
  /// for the longest and a hover never moves the form.
  public List<String> helpTexts() {
    return guidance.hints();
  }

  public interface CellControls {
    JComponent block(JTextField field);

    default JComponent block(JTextField field, Supplier<String> written) {
      return block(field);
    }

    default void blockSaved(JTextField field) {}

    /// What the block list says of a block's state properties, or empty when it is not read yet or
    /// has no such block. `ready` runs on the event thread if a read that this starts answers.
    default Optional<BlockProperties> properties(String block, Runnable ready) {
      return Optional.empty();
    }

    JComponent adoption(JButton toggle, boolean adopted);

    default JComponent adoptionStatus(boolean adopted) {
      return note(adopted ? "Adoption is in place." : "Adoption is not set for this element.");
    }
  }

  private final @Nullable CellControls cellControls;
  private final EditAvailability editAvailability;
  private @Nullable Member inlineAdoption;

  public void refreshDrawingAvailability() {
    drawGates.forEach(Runnable::run);
  }

  public void setSiteBounds(@Nullable Span bounds) {
    siteBounds = bounds;
    refreshDrawingAvailability();
  }

  private MemberPresentation p(Member member) {
    return values.p(member);
  }

  private @Nullable MemberValue value(Member m) {
    return values.value(m);
  }

  private boolean editable() {
    return readOnly == null;
  }

  private boolean canEditValues() {
    return editable() && (!setup.needed() || (setup.staging() && !write.pending()));
  }

  private @Nullable String setUnavailable(Member member) {
    if (member.type() == MemberType.UNSUPPORTED)
      return "This version of Studio cannot edit this kind of setting.";
    if (!canEditValues()) return readOnly == null ? "This setting cannot be edited now." : readOnly;
    return editAvailability.unavailable(member.name(), false);
  }

  private boolean canAddSetting(Member m) {
    return value(m) == null
        && !values.namesKitByDefault(m)
        && m.type() != MemberType.UNSUPPORTED
        && !values.isDraft(m)
        && values.applies(m)
        && editAvailability.unavailable(m.name(), false) == null;
  }

  private static final String ADOPT_ACTION = "inspector.adoptSetting";

  private String addSettingAction() {
    return values.siteSettings() ? "inspector.addSiteSetting" : "inspector.addSetting";
  }

  private String removeSettingAction(Member member) {
    if (values.isDraft(member)) return "inspector.cancelSettingDraft";
    return values.siteSettings() ? "inspector.removeSiteSetting" : "inspector.removeSetting";
  }

  private void render() {
    render(null, captureInheritedInput());
  }

  private void render(
      SettingPicker.@Nullable State disclosure,
      InheritedSettingRequest.@Nullable Input inheritedInput) {
    if (disposed) return;
    submissions.forgetChanged(controls::focusDestination);
    resetRenderedForm();
    var addable =
        setup.staging() ? List.<Member>of() : members.stream().filter(this::canAddSetting).toList();
    // Adoption has one possible value, so it keeps a one-step control of its own whenever it is
    // unset. Add setting and the list offer only the other unset settings.
    inlineAdoption =
        editable() && cellControls != null
            ? addable.stream().filter(MemberForm::inPlaceOnly).findFirst().orElse(null)
            : null;
    var unset = addable.stream().filter(member -> member != inlineAdoption).toList();
    if (disclosure != null && editable() && !unset.isEmpty()) mountPicker(unset, disclosure);
    else renderSettings(unset);
    restoreInheritedInput(inheritedInput);
    if (picker == null) refusals.remount(submissions::changeAddress);
    rendering = false;
    lastSelection = shapes.current().orElse(null);
    highlight();
    refreshSelectionStrip();
    refreshDrawingAvailability();
    revalidate();
    repaint();
  }

  private void renderSettings(List<Member> unset) {
    var rows = new ArrayList<Component>();
    var set =
        setup.staging() ? setup.required() : members.stream().filter(values::visible).toList();
    columns = ShapeSummary.measure(this, shapes.shapes());
    addSettingControls(rows, unset, set);
    addMemberGroups(rows, set);
    placeAddSetting(rows, set);
    if (setup.staging()) rows.add(setup.actions(this::onFormAction));
    var page = Ui.column(StudioTheme.px("space-2"), rows.toArray(Component[]::new));
    QuietFields.apply(page);
    bindSetupCancel(page);
    body.add(page, BorderLayout.NORTH);
    // Bound to this render's lifetime, not whichever render is current later.
    var lifetime = inputs;
    submissions.rebind(controls::focusDestination, lifetime::isOpen);
    submissions.restoreKept(controls::focusDestination);
  }

  private InheritedSettingRequest.@Nullable Input captureInheritedInput() {
    if (inheritedRequest == null) return null;
    var address = inheritedRequest.address();
    return inheritedRequest.capture(controls.focus(address.member()), values.textBinding(address));
  }

  private void restoreInheritedInput(InheritedSettingRequest.@Nullable Input previous) {
    if (inheritedRequest == null) return;
    var address = inheritedRequest.address();
    if (!inheritedRequest.bind(
        controls.focus(address.member()), values.textBinding(address), previous))
      inheritedRequest = null;
  }

  private void resetRenderedForm() {
    rendering = true;
    if (inheritedRequest != null) inheritedRequest.removing(body);
    releaseInheritedField();
    // A row can receive viewport or focus callbacks while its controls are being removed.
    inputs.close();
    inputs = newInputs();
    focusedShape = null;
    body.removeAll();
    controls = new RenderedControls(this);
    refusals.clear();
    guidance.resetHints();
    drawGates.clear();
    draftNotes.clear();
    elementChoices.clear();
    picturesWaiting = false;
    picker = null;
  }

  private MemberInputs newInputs() {
    var numbers = new MemberNumberInputs(drawing, () -> siteBounds, setup.staging());
    return new MemberInputs(
        setup.staging(),
        this::setUnavailable,
        actions,
        new MemberInputs.Observer() {
          @Override
          public void edited(Member member, Component component) {
            inputChanged(member, component);
          }

          @Override
          public boolean writing() {
            return write.pending();
          }

          @Override
          public void refused(ShapeId address, @Nullable String message) {
            refusals.show(address, message);
          }

          @Override
          public void stageValidity(String name, boolean valid) {
            setup.validity(name, valid);
          }
        },
        numbers,
        new MemberShapeInputs(() -> siteBounds, actions, drawGates::add),
        references);
  }

  private void addSettingControls(List<Component> rows, List<Member> unset, List<Member> set) {
    if (!editable()) {
      // A form that can't be edited says why.
      var reason = note(Objects.requireNonNull(readOnly));
      // The rows below pack close together. This is about all of them, so it stands apart.
      reason.setBorder(Ui.pad(0, 0, StudioTheme.px("space-8"), 0));
      rows.add(reason);
      if (readOnlyAction != null) rows.add(Ui.row(0, readOnlyAction));
    }
    if (setup.staging())
      rows.add(note("Fill in the required settings, then save them to settings.ae."));
    if (editable() && !unset.isEmpty()) {
      var addSetting =
          Buttons.link(
              values.siteSettings() ? "Add " + values.settingName() + " setting…" : "Add setting",
              Buttons.Height.COMPACT);
      controls.addSetting(addSetting);
      addSetting.setName(values.siteSettings() ? "addSiteSetting" : "addSetting");
      onFormAction(addSetting, addSettingAction());
      if (set.isEmpty() && !values.siteSettings() && headerAction == null)
        rows.add(line(Ui.label("No settings set.", "text-secondary"), addSetting));
    } else if (set.isEmpty() && !values.siteSettings())
      rows.add(Ui.small("No settings set.", "text-secondary"));
  }

  private void addMemberGroups(List<Component> rows, List<Member> set) {
    var groups = new ArrayList<JComponent>();
    var remaining = new ArrayList<>(set);
    for (var group : presentation.groups()) {
      var entries =
          remaining.stream()
              .filter(m -> p(m).group().filter(group.id()::equals).isPresent())
              .toList();
      if (entries.isEmpty()) continue;
      groups.add(group(group.label(), entries));
      remaining.removeAll(entries);
    }
    if (!groups.isEmpty() && !remaining.isEmpty()) groups.add(group("Other", remaining));
    else if (!remaining.isEmpty()) groups.add(group(null, remaining));
    if (!groups.isEmpty()) rows.add(new GroupColumns(groups));
  }

  private void placeAddSetting(List<Component> rows, List<Member> set) {
    var addSetting = controls.addSetting();
    if (headerAction != null) headerAction.accept(addSetting);
    else if (addSetting != null && values.siteSettings()) rows.addFirst(line(addSetting));
    else if (addSetting != null && !set.isEmpty()) rows.add(line(addSetting));
    if (inlineAdoption != null) {
      var adopt = Buttons.link("Adopt matching blocks", Buttons.Height.COMPACT);
      adopt.setName("adoptSetting");
      controls.adoptSetting(adopt);
      controls.putFocus(inlineAdoption.name(), adopt);
      onFormAction(adopt, ADOPT_ACTION);
      // Adoption is inline only where there are cell controls.
      rows.add(Objects.requireNonNull(cellControls).adoption(adopt, false));
    }
    if (cellControls != null)
      members.stream()
          .filter(MemberForm::inPlaceOnly)
          .filter(member -> !values.visible(member) && setUnavailable(member) != null)
          .findFirst()
          .ifPresent(member -> adoptionStatus(rows, false, setUnavailable(member)));
  }

  private void adoptionStatus(List<Component> rows, boolean adopted, @Nullable String unavailable) {
    // Both callers have checked for cell controls.
    rows.add(Objects.requireNonNull(cellControls).adoptionStatus(adopted));
    if (readOnly == null && unavailable != null) rows.add(note(unavailable));
  }

  private void bindSetupCancel(JComponent page) {
    if (setup.staging()) {
      var lifetime = inputs;
      bind(
          page,
          "ESCAPE",
          "inspector.cancelRequiredSiteSettings",
          () -> dispatchFormAction(lifetime, "inspector.cancelRequiredSiteSettings"));
    }
  }

  private RequiredSetup.Updates setupUpdates() {
    return new RequiredSetup.Updates() {
      @Override
      public void rerender() {
        render();
      }

      @Override
      public void focusFirst(String member) {
        focusAfterLayout(controls.focus(member));
      }

      @Override
      public void focusAddSetting() {
        focusAfterLayout(controls.addSetting());
      }

      @Override
      public void focus(JComponent target) {
        focusAfterLayout(target);
      }

      @Override
      public void shapesChanged() {
        rebuildLocalShapes();
      }
    };
  }

  /// A titled group is one rounded group. Without a title, a shape, list or block setting gets a
  /// group of its own and the plain settings between them share one, so each group still reads as
  /// one thing.
  private JComponent group(@Nullable String title, List<Member> entries) {
    var grid = new FormLine.Grid();
    JComponent column;
    if (title != null) {
      var rows = new ArrayList<Component>();
      for (var m : entries) rows.add(memberRow(m, grid));
      column = new InspectorGroup(groupTitle(title), insetBody(rows));
    } else {
      column = untitledGroups(entries, grid);
    }
    var formRows = new ArrayList<FormRow>();
    collectFormRows(column, formRows);
    FormRow.alignLabels(formRows);
    column.putClientProperty(LABEL_GROUP, Boolean.TRUE);
    return column;
  }

  private JComponent untitledGroups(List<Member> entries, FormLine.Grid grid) {
    var groups = new ArrayList<Component>();
    var plain = new ArrayList<Component>();
    for (var m : entries) {
      var row = memberRow(m, grid);
      if (standsAlone(m)) {
        closePlainGroup(groups, plain);
        groups.add(grouped(row) ? row : new InspectorGroup(null, insetBody(List.of(row))));
      } else {
        plain.add(row);
      }
    }
    closePlainGroup(groups, plain);
    return Ui.column(StudioTheme.px("space-8"), groups.toArray(Component[]::new));
  }

  private static void closePlainGroup(List<Component> groups, List<Component> plain) {
    if (plain.isEmpty()) return;
    groups.add(new InspectorGroup(null, insetBody(plain)));
    plain.clear();
  }

  /// Member rows place themselves on the group's edge, so their column is not inset again.
  private static JComponent insetBody(List<Component> rows) {
    var body = Ui.column(StudioTheme.px("space-2"), rows.toArray(Component[]::new));
    body.putClientProperty(InspectorGroup.FLUSH, Boolean.TRUE);
    return body;
  }

  private boolean standsAlone(Member m) {
    return !FormValues.scalar(m.type()) || cellBlock(m) || blockProperties(m);
  }

  /// A cell control may supply its own group, as the block does, so it is not grouped twice.
  private static boolean grouped(Component row) {
    return row instanceof InspectorGroup
        || row instanceof Container container
            && container.getComponentCount() > 0
            && container.getComponent(0) instanceof InspectorGroup;
  }

  private static void collectFormRows(Component component, List<FormRow> rows) {
    if (component instanceof BoxField || component instanceof CoordinateField) return;
    if (component instanceof FormRow row) {
      rows.add(row);
    } else if (component instanceof Container container) {
      for (var child : container.getComponents()) collectFormRows(child, rows);
    }
  }

  private static JLabel groupTitle(String title) {
    return Ui.title(Html.literal(title));
  }

  private static JPanel line(Component... children) {
    return new FormLine(children);
  }

  private static boolean inPlaceOnly(Member member) {
    return member.name().equals("adopt")
        && member.type() == MemberType.CHOICE
        && member.words().equals(List.of("in_place"))
        && !member.required();
  }

  /// A member's rows, each on the group's text edge except shape rows, which inset themselves so
  /// their hover and focus states can span the group.
  private JComponent memberRow(Member m, FormLine.Grid grid) {
    var content = memberContent(m, grid);
    if (content.getClientProperty(InspectorGroup.FLUSH) == null) {
      InspectorGroup.inset(content);
      return content;
    }
    for (var row : content.getComponents()) InspectorGroup.inset(row);
    return content;
  }

  private JComponent memberContent(Member m, FormLine.Grid grid) {
    var p = p(m);
    var defaultValue = values.siteDefault(m);
    var value = value(m);
    var inactive = values.unusedWhen(p);
    var memberAddress = new ShapeId(m.name(), -1, null);
    if (setup.staging() && value == null && !FormValues.scalar(m.type()))
      return requiredCollection(m, p);
    if (inactive != null && value != null && !FormValues.scalar(m.type())) {
      return inactiveCollection(m, p, value, inactive, memberAddress);
    }
    var rows = new ArrayList<Component>();
    if (value instanceof MemberValue.BoxValue || value instanceof MemberValue.PositionsValue) {
      var id = new ShapeId(m.name(), -1, null);
      rows.add(shapeRow(m, id, p.label(), value));
    } else if (value instanceof MemberValue.RecordsValue records) {
      recordRows(rows, m, p, records);
    } else if (value instanceof MemberValue.ElementsValue
        || value == null && p.inheritedValue().orElse(null) instanceof MemberValue.ElementsValue) {
      referenceRows(rows, m, p, value);
    } else if (m.type() == MemberType.ELEMENT) {
      elementChoice(m, memberAddress, add -> elementRows(add, m), rows::add);
    } else {
      scalarRows(rows, m, p, value, defaultValue, inactive);
    }
    if (!refusals.has(memberAddress)) rows.add(refusals.row(memberAddress, false));
    var column = Ui.column(0, rows.toArray(Component[]::new));
    // Each row of this column is placed on the group's edge by memberRow.
    column.putClientProperty(InspectorGroup.FLUSH, Boolean.TRUE);
    return column;
  }

  private void elementRows(Consumer<JComponent> add, Member m) {
    var p = p(m);
    var built = new ArrayList<Component>();
    scalarRows(built, m, p, value(m), values.siteDefault(m), values.unusedWhen(p));
    for (var row : built) add.accept((JComponent) row);
  }

  private void referenceRows(
      List<Component> rows, Member m, MemberPresentation p, @Nullable MemberValue value) {
    var refs =
        (MemberValue.ElementsValue) (value == null ? p.inheritedValue().orElseThrow() : value);
    var address = new ShapeId(m.name(), -1, null);
    var title = Ui.small(Html.literal(p.label()), "text-secondary");
    var field = MemberInputs.Field.scalar(m, p, refs, Optional.empty(), true);
    var reference = inputs.referenceList(field, edit -> submissions.submit(m, edit, true));
    trackReference(field, reference);
    if (p.inherits().isPresent())
      rows.add(line(title, valueSource(reference, p, m.type(), value, address)));
    else rows.add(values.isDraft(m) ? line(title, remove(m, -1)) : line(title));
    controls.putFocus(m.name(), reference.focusTarget());
    controls.putAddress(address, reference.focusTarget());
    rows.add(reference);
    draftNote(rows, m);
  }

  private JComponent requiredCollection(Member m, MemberPresentation p) {
    var add =
        Buttons.secondary("Set " + p.label().toLowerCase(Locale.ROOT), Buttons.Height.COMPACT);
    add.setName("set-required-" + m.name());
    onRowAction(add, new ShapeId(m.name(), -1, null), "inspector.addRow");
    controls.putFocus(m.name(), add);
    return line(add, Ui.small("Required", "text-secondary"));
  }

  private JComponent inactiveCollection(
      Member m, MemberPresentation p, MemberValue value, String inactive, ShapeId memberAddress) {
    var rows = new ArrayList<Component>();
    var title = Ui.label(Html.literal(p.label()), "text-primary");
    rows.add(canEditValues() && !m.required() ? line(title, remove(m, -1)) : line(title));
    if (value instanceof MemberValue.BoxValue || value instanceof MemberValue.PositionsValue) {
      rows.add(note(ShapeNumbers.summary(value)));
    } else {
      inactiveRows(rows, m, value);
    }
    rows.add(note(inactive));
    rows.add(refusals.row(memberAddress, false));
    return Ui.column(0, rows.toArray(Component[]::new));
  }

  private void recordRows(
      List<Component> rows, Member m, MemberPresentation p, MemberValue.RecordsValue records) {
    rows.add(listHeading(m));
    for (int index = 0; index < records.rows().size(); index++) {
      recordRow(rows, m, p, records.rows().get(index), index);
    }
    draftNote(rows, m);
  }

  private void recordRow(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      Map<String, MemberValue> record,
      int index) {
    boolean hasShape = false;
    for (var field : m.fields()) {
      var geometry = record.get(field.name());
      if (values.unusedWhen(m, field, record) != null) continue;
      if (geometry instanceof MemberValue.BoxValue
          || geometry instanceof MemberValue.PositionsValue) {
        rows.add(
            shapeRow(m, new ShapeId(m.name(), index, field.name()), p.rowName(index), geometry));
        hasShape = true;
      }
    }
    if (!hasShape) rows.add(recordHeader(m, index));
    for (var field : m.fields()) {
      recordField(rows, m, p, record, index, field, hasShape);
    }
  }

  private void recordField(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      Map<String, MemberValue> record,
      int index,
      Member.Field field,
      boolean hasShape) {
    var inactiveField = values.unusedWhen(m, field, record);
    if (inactiveField != null && !record.containsKey(field.name())) return;
    if (!canEditValues()
        && !record.containsKey(field.name())
        && FormValues.inherited(p.field(field.name()), null).isEmpty()) return;
    if (field.type() == MemberType.BOX || field.type() == MemberType.POSITIONS) {
      recordGeometryField(rows, m, p, record, index, field, inactiveField);
    } else if (!hasShape) {
      fieldRows(rows::add, m, index, field, record.get(field.name()), inactiveField);
    }
  }

  private void recordGeometryField(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      Map<String, MemberValue> record,
      int index,
      Member.Field field,
      @Nullable String inactiveField) {
    if (inactiveField != null && record.containsKey(field.name())) {
      var id = new ShapeId(m.name(), index, field.name());
      var caption =
          Ui.small(
              Html.literal(
                  p(m).field(field.name()).label()
                      + ": "
                      + ShapeNumbers.summary(record.get(field.name()))),
              "text-secondary");
      var reset =
          canEditValues() && !field.required() ? removeField(id, p(m).field(field.name())) : null;
      var inactiveGeometry = reset == null ? line(caption) : line(caption, reset);
      rows.add(indented(Ui.column(0, inactiveGeometry, note(inactiveField))));
      return;
    }
    if (canEditValues() && !record.containsKey(field.name())) {
      var id = new ShapeId(m.name(), index, field.name());
      var fp = p.field(field.name());
      var add = Buttons.link("Add " + fp.label().toLowerCase(Locale.ROOT), Buttons.Height.COMPACT);
      track(add, m, index, id, fp.help(field.type()));
      onRowAction(add, id, "inspector.addShape");
      if (drawing != null) drawGates.add(() -> gate(add, drawing.pickReason(id), add.getText()));
      rows.add(indented(line(add)));
    }
  }

  private void scalarRows(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      @Nullable MemberValue value,
      Optional<MemberValue> defaultValue,
      @Nullable String inactive) {
    if (blockProperties(m) && inactive == null) {
      blockPropertyRows(rows, m, p, value);
      return;
    }
    var parts = new ArrayList<Component>();
    var address = new ShapeId(m.name(), -1, null);
    var title = Ui.label(Html.literal(p.label()), "text-primary");
    parts.add(title);
    var repair =
        choiceRepair != null && choiceRepair.member().equals(m.name()) ? choiceRepair : null;
    var field = MemberInputs.Field.scalar(m, p, value, defaultValue, inactive == null);
    var editor = scalarEditor(field, repair);
    var target = MemberInputs.focusTarget(editor);
    title.setLabelFor(target);
    var fallback =
        defaultValue.or(() -> FormValues.inherited(p, value).flatMap(key -> p.inheritedValue()));
    if (value == null && fallback.isPresent() && !(editor instanceof NumberField))
      showPlaceholder(
          editor, p, m.type(), fallback.get(), FormValues.inherited(p, value).isPresent());
    parts.add(editor);
    controls.putFocus(m.name(), target);
    controls.putAddress(address, target);
    track(target, m, -1, null, rowHelp(p, m.type()));
    if (!(editor instanceof NumberField))
      p.unit().ifPresent(u -> parts.add(Ui.small(Html.literal(u), "text-secondary")));
    if (defaultValue.isPresent()) parts.add(Ui.small("Default", "text-muted"));
    if (setup.staging()) parts.add(Ui.small("Required", "text-secondary"));
    JButton reset = scalarReset(m, value);
    if (p.inherits().isPresent()) parts.add(valueSource(editor, p, m.type(), value, address));
    else if (reset != null) parts.add(reset);
    if (cellScalarRows(rows, m, value, parts, editor, reset, repair, address)) return;
    if (editor instanceof PicturePicker picker) {
      pictureRows(rows, m, p, inactive, repair, address, target, reset, picker);
    } else {
      ordinaryScalarRows(rows, field, inactive, parts, editor, reset, repair);
    }
  }

  private @Nullable JButton scalarReset(Member member, @Nullable MemberValue value) {
    return canEditValues()
            && member.type() != MemberType.UNSUPPORTED
            && (values.isDraft(member)
                || (value != null
                    && !member.required()
                    && editAvailability.unavailable(member.name(), true) == null))
        ? remove(member, -1)
        : null;
  }

  private boolean cellBlock(Member member) {
    return cellControls != null
        && member.name().equals("block")
        && member.type() == MemberType.RESOURCE_ID;
  }

  private boolean blockProperties(Member member) {
    return cellControls != null
        && member.type() == MemberType.PROPERTIES
        && p(member).inherits().isEmpty()
        && !setup.staging();
  }

  /// The block's state properties, in a group of their own as the block is.
  private void blockPropertyRows(
      List<Component> rows, Member m, MemberPresentation p, @Nullable MemberValue value) {
    var address = new ShapeId(m.name(), -1, null);
    var editor = propertiesEditor(m, p, value);
    var target = MemberInputs.focusTarget(editor);
    var title = groupTitle(p.label());
    title.setLabelFor(target);
    controls.putFocus(m.name(), target);
    controls.putAddress(address, target);
    trackTree(editor, m, -1, null, rowHelp(p, m.type()));
    var reset = scalarReset(m, value);
    var header =
        reset == null ? Ui.row(0, title) : Ui.row(0, title, Box.createHorizontalGlue(), reset);
    // The group pads its body, and a text field would paint that padding as part of itself.
    var content =
        editor instanceof BlockPropertyRows shown && shown.isEmpty()
            ? note("This block has no properties.")
            : Ui.stack(0, editor);
    rows.add(new InspectorGroup(header, content));
    rows.add(refusals.row(address, false));
  }

  private JComponent propertiesEditor(Member m, MemberPresentation p, @Nullable MemberValue value) {
    Supplier<Map<String, String>> written =
        () -> value(m) instanceof MemberValue.PropertiesValue set ? set.entries() : Map.of();
    if (setUnavailable(m) != null) return new BlockPropertyRows(written.get());
    var lifetime = inputs;
    var text = new JTextField[1];
    var known =
        members.stream()
            .filter(this::cellBlock)
            .findFirst()
            .flatMap(block ->
                // cellBlock picks a member only where there are cell controls.
                Objects.requireNonNull(cellControls)
                    .properties(blockText(block), () -> propertiesKnown(m, lifetime, text[0])));
    if (known.isEmpty()) {
      var field = MemberInputs.Field.scalar(m, p, value, Optional.empty(), true);
      var editor = scalarEditor(field, null);
      if (editor instanceof JTextField typed) text[0] = typed;
      return editor;
    }
    var rows = new BlockPropertyRows[1];
    rows[0] =
        new BlockPropertyRows(
            known.get(),
            written,
            next -> {
              if (!lifetime.isOpen()) return;
              var address = new ShapeId(m.name(), -1, null);
              submissions.submit(
                  m, new MemberInputs.Edit(address, null, rows[0], next, false), true);
            });
    inputs.trackEdits(rows[0], m);
    return rows[0];
  }

  /// Replaces the text field with a row for each property once the block list is read. Text being
  /// typed stays until it is saved, and the rows then come with the next render.
  private void propertiesKnown(Member m, MemberInputs lifetime, @Nullable JTextField field) {
    if (disposed || !lifetime.isOpen() || picker != null || write.pending() || field == null)
      return;
    if (!field.getText().equals(ValueControl.text(value(m)))) return;
    var focus = captureStructuralFocus();
    var displaced = DisplacedFocus.before(focus.owner(), body);
    render(null, focus.inheritedInput());
    var matching = structuralFocusDestination(m, false, focus.control());
    var target = focus.owner() == field ? controls.focus(m.name()) : matching;
    restoreFocus(focus.control(), displaced, matching, target);
  }

  private String blockText(Member member) {
    var current = value(member);
    return current == null ? "" : String.valueOf(current.toJson());
  }

  private JComponent scalarEditor(MemberInputs.Field field, @Nullable ChoiceRepair repair) {
    if (repair != null) return inputs.repairChoice(field, repair);
    var member = field.member();
    var editor =
        inputs.create(
            field,
            () -> value(member),
            edit ->
                submissions.submit(
                    member,
                    edit,
                    !setup.staging()
                        && (values.isDraft(member)
                            || field.written() == null
                            || field.type() == MemberType.CHOICE
                            || field.presentation().coordinate().isPresent())),
            cellBlock(member));
    trackReference(field, editor);
    return editor;
  }

  private boolean cellScalarRows(
      List<Component> rows,
      Member m,
      @Nullable MemberValue value,
      List<Component> parts,
      JComponent editor,
      @Nullable JButton reset,
      @Nullable ChoiceRepair repair,
      ShapeId address) {
    if (cellBlock(m) && editor instanceof JTextField field && parts.size() == 2 && repair == null) {
      if (readOnly != null) field.putClientProperty(PANE_READ_ONLY, readOnly);
      // cellBlock is true only where there are cell controls.
      rows.add(Objects.requireNonNull(cellControls).block(field, () -> blockText(m)));
      rows.add(refusals.row(address, false));
      return true;
    }
    if (cellControls != null
        && inPlaceOnly(m)
        && repair == null
        && value instanceof MemberValue.TextValue text
        && text.text().equals("in_place")) {
      if (reset == null) adoptionStatus(rows, true, editAvailability.unavailable(m.name(), true));
      else {
        controls.putFocus(m.name(), reset);
        controls.putAddress(address, reset);
        rows.add(cellControls.adoption(reset, true));
      }
      rows.add(refusals.row(address, false));
      return true;
    }
    return false;
  }

  private void pictureRows(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      @Nullable String inactive,
      @Nullable ChoiceRepair repair,
      ShapeId address,
      JComponent target,
      @Nullable JButton reset,
      PicturePicker picker) {
    // Tiles need the Inspector's full width, so the label sits above them as for a list.
    var heading = Ui.small(Html.literal(p.label()), "text-secondary");
    heading.setLabelFor(target);
    track(heading, m, -1, null, rowHelp(p, m.type()));
    rows.add(reset != null ? line(heading, reset) : line(heading));
    if (reset != null) picker.onClear(() -> reset.doClick(0));
    rows.add(picker);
    rows.add(refusals.row(address, false));
    if (inactive != null) rows.add(note(inactive));
    if (repair != null) refusals.showAt(address, repair.message());
  }

  private void ordinaryScalarRows(
      List<Component> rows,
      MemberInputs.Field field,
      @Nullable String inactive,
      List<Component> parts,
      JComponent editor,
      @Nullable JButton reset,
      @Nullable ChoiceRepair repair) {
    var m = field.member();
    var p = field.presentation();
    var address = field.address();
    var scalar = memberRow(p, m.type(), editor, address);
    if (parts.size() > 2)
      scalar.setMeta(
          Ui.row(
              StudioTheme.px("space-4"), parts.subList(2, parts.size()).toArray(Component[]::new)));
    if (reset != null) {
      scalar.setFocusable(true);
      track(scalar, m, -1, null, rowHelp(p, m.type()));
      bind(scalar, "DELETE", removeSettingAction(m), () -> reset.doClick(0));
    }
    track(scalar.label(), m, -1, null, rowHelp(p, m.type()));
    rows.add(scalar);
    rows.add(refusals.row(address, false));
    addLevelNote(rows::add, editor, field, false);
    if (inactive != null) rows.add(note(inactive));
    if (repair != null) refusals.showAt(address, repair.message());
  }

  private void inactiveRows(List<Component> rows, Member member, MemberValue value) {
    var display = p(member);
    if (value instanceof MemberValue.RecordsValue records) {
      for (int i = 0; i < records.rows().size(); i++) {
        var row = records.rows().get(i);
        rows.add(note(display.rowName(i)));
        for (var field : member.fields()) {
          var saved = row.get(field.name());
          if (saved == null) continue;
          var format = display.field(field.name());
          rows.add(note(format.label() + ": " + format.display(field.type(), saved)));
        }
      }
    } else if (value instanceof MemberValue.ElementsValue refs) {
      for (int i = 0; i < refs.names().size(); i++)
        rows.add(
            note(
                MemberNames.referenceRow(
                    refs.names().get(i),
                    display.rowName(i),
                    name -> references.elements().contains(references.identity(name)))));
    }
    rows.add(
        ProblemDetails.disclosure(
            "inactive-" + member.name() + "-details", Json.encode(value.toJson())));
  }

  private void showPlaceholder(
      JComponent editor,
      MemberPresentation p,
      MemberType type,
      MemberValue fallback,
      boolean inherited) {
    String text = p.display(type, fallback);
    if (editor instanceof DataFileField file) editor = file.input();
    if (editor instanceof JTextField field) {
      field.putClientProperty("JTextField.placeholderText", text);
      if (inherited)
        field
            .getAccessibleContext()
            .setAccessibleDescription((values.assembly ? "Assembly value " : "Site value ") + text);
    } else if (editor instanceof JLabel label) {
      label.setText(Html.literal(text));
      StudioTheme.fg(label, "text-muted");
    } else if (editor instanceof JComboBox<?> choice) {
      choice.putClientProperty("settingPlaceholder", text);
    }
  }

  private JComponent valueSource(
      JComponent field,
      MemberPresentation presentation,
      MemberType type,
      @Nullable MemberValue value,
      ShapeId address) {
    var lifetime = inputs;
    var source =
        new org.assemblyengine.studio.ui.kit.ValueSource(
            field,
            value == null
                ? org.assemblyengine.studio.ui.kit.ValueSource.Source.SITE
                : org.assemblyengine.studio.ui.kit.ValueSource.Source.HERE,
            () -> {
              if (!lifetime.isOpen()) return;
              if (value == null && field instanceof NumberField number) number.restore();
              else runAddressAction(address, "inspector.resetToSite");
            },
            values.assembly);
    source.setName("source-" + suffix(address));
    source.setResetEnabled(canEditValues());
    presentation
        .inheritedValue()
        .ifPresent(site -> source.setSiteValueDescription(presentation.display(type, site)));
    return source;
  }

  private static JComponent indented(JComponent row) {
    var inset = StudioTheme.px("space-24");
    row.setBorder(Ui.pad(0, inset, 0, 0));
    if (!(row instanceof FormLine) && !(row instanceof FormRow))
      row.setMaximumSize(row.getPreferredSize());
    return row;
  }

  private void fieldRows(
      Consumer<JComponent> add,
      Member m,
      int index,
      Member.Field field,
      @Nullable MemberValue value,
      @Nullable String inactive) {
    if (field.type() != MemberType.ELEMENT) {
      buildFieldRows(add, m, index, field, value, inactive);
      return;
    }
    var address = new ShapeId(m.name(), index, field.name());
    elementChoice(
        m,
        address,
        rows -> buildFieldRows(rows, m, index, field, values.valueAt(m, address), inactive),
        add);
  }

  private void buildFieldRows(
      Consumer<JComponent> add,
      Member m,
      int index,
      Member.Field field,
      @Nullable MemberValue value,
      @Nullable String inactive) {
    var fp = p(m).field(field.name());
    var binding = MemberInputs.Field.record(m, index, field, fp, value, inactive == null);
    var address = binding.address();
    var title = Ui.small(Html.literal(fp.label()), "text-secondary");
    var control =
        inputs.create(binding, () -> values.valueAt(m, address), edit -> saveRecordField(m, edit));
    trackReference(binding, control);
    var target = MemberInputs.focusTarget(control);
    controls.putAddress(address, target);
    target.putClientProperty("address", address);
    String hint = rowHelp(fp, field.type());
    track(target, m, index, addresses.shapeOf(m, index), hint);
    var inheritance = FormValues.inherited(fp, value);
    if (inheritance.isPresent() && !(control instanceof NumberField))
      showPlaceholder(control, fp, field.type(), fp.inheritedValue().orElseThrow(), true);
    title.setLabelFor(control);
    title.putClientProperty("address", address);
    track(title, m, index, addresses.shapeOf(m, index), hint);
    var parts = new ArrayList<Component>(List.of(title, control));
    if (!(control instanceof NumberField))
      fp.unit().ifPresent(u -> parts.add(Ui.small(Html.literal(u), "text-secondary")));
    if (fp.inherits().isPresent())
      parts.add(valueSource(control, fp, field.type(), value, address));
    else if (canEditValues() && value != null && !field.required())
      parts.add(removeField(address, fp));
    var line = memberRow(fp, field.type(), control, address);
    if (parts.size() > 2)
      line.setMeta(
          Ui.row(
              StudioTheme.px("space-4"), parts.subList(2, parts.size()).toArray(Component[]::new)));
    line.label().putClientProperty("address", address);
    track(line.label(), m, index, addresses.shapeOf(m, index), hint);
    // A record's fields sit in the record's own column, like its box, so labels share one edge.
    var row = inactive == null ? line : Ui.column(0, line, note(inactive));
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    add.accept(row);
    add.accept(refusals.row(address, false));
    addLevelNote(add, control, binding, false);
  }

  private void addLevelNote(
      Consumer<JComponent> add, JComponent editor, MemberInputs.Field field, boolean indent) {
    var note = inputs.bindLevel(editor, field, indent, drawGates::add);
    if (note != null) add.accept(note);
  }

  private void trackReference(MemberInputs.Field field, JComponent control) {
    if (!(control instanceof ReferenceList reference)) return;
    int row = field.address().row();
    trackTree(
        reference,
        field.member(),
        row,
        addresses.shapeOf(field.member(), row),
        rowHelp(field.presentation(), field.member().type()));
    inputs.references.trackTarget(reference, reference);
  }

  private JButton removeField(ShapeId address, MemberPresentation presentation) {
    var reset = Buttons.link(values.settingVerb(presentation, false), Buttons.Height.COMPACT);
    reset.setName("remove-" + suffix(address));
    var lifetime = inputs;
    reset.addActionListener(e -> {
      if (lifetime.isOpen()) runAddressAction(address, "inspector.removeField");
    });
    bind(reset, "DELETE", "inspector.removeField", () -> reset.doClick(0));
    return reset;
  }

  private FormRow memberRow(
      MemberPresentation presentation, MemberType type, JComponent control, ShapeId address) {
    FormGuidance.describeControl(control, presentation, type);
    var label = Html.literal(presentation.label());
    if (!(control instanceof NumberField number)) return new FormRow(label, control);
    var lifetime = inputs;
    return new FormRow(label, number, reason -> lifetime.report(address, reason));
  }

  private void saveRecordField(Member m, MemberInputs.Edit edit) {
    saveRecordField(m, edit.address(), edit);
  }

  private void saveRecordField(Member m, ShapeId address, MemberInputs.Edit edit) {
    var next = edit.value();
    // A record field is edited in a row of a written list.
    var records = Objects.requireNonNull((MemberValue.RecordsValue) value(m));
    // And its address names that field.
    var field = Objects.requireNonNull(address.field());
    boolean structural =
        addresses.shapeOf(m, address.row()) != null
            || m.fields().stream().anyMatch(f -> p(m).field(f.name()).appliesWhen().isPresent())
            || p(m).field(field).inherits().isPresent()
            || next instanceof MemberValue.BoxValue
            || next instanceof MemberValue.PositionsValue;
    submissions.submit(
        m,
        edit.withValue(MemberCollections.setField(records, address.row(), field, next)),
        structural);
  }

  private JPanel recordHeader(Member m, int index) {
    var name = Ui.small(Html.literal(p(m).rowName(index)), "text-primary");
    track(name, m, index, null, rowHelp(p(m), m.type()));
    return canEditValues() ? line(name, remove(m, index)) : line(name);
  }

  private JPanel listHeading(Member m) {
    var parts = new ArrayList<Component>();
    var title = Ui.small(Html.literal(p(m).label()), "text-secondary");
    track(title, m, -1, null, rowHelp(p(m), m.type()));
    parts.add(title);
    if (canEditValues()) {
      parts.add(listAdd(m));
      if (values.isDraft(m) || !m.required() && values.rowCount(m) == 0) parts.add(remove(m, -1));
    }
    return line(parts.toArray(Component[]::new));
  }

  private JButton listAdd(Member m) {
    boolean draw = ShapeAddresses.draws(m) && drawing != null;
    String label = values.listAddLabel(m);
    var button = Buttons.link(Html.literal(label), Buttons.Height.COMPACT);
    button.getAccessibleContext().setAccessibleName(label);
    button.setToolTipText(label);
    button.setName("add-" + m.name());
    onRowAction(
        button, new ShapeId(m.name(), -1, null), draw ? "inspector.addShape" : "inspector.addRow");
    // draw is true only with a drawing tool.
    if (draw)
      drawGates.add(() -> gate(button, Objects.requireNonNull(drawing).addReason(m.name()), label));
    controls.putFocusIfAbsent(m.name(), button);
    track(button, m, -1, null, rowHelp(p(m), m.type()));
    return button;
  }

  private JButton remove(Member m, int index) {
    String id = index < 0 ? removeSettingAction(m) : "inspector.removeRow";
    String title = index < 0 ? values.resetLabel(m) : values.rowRemoveLabel(m);
    var button =
        index < 0
            ? Buttons.link(title, Buttons.Height.COMPACT)
            : Buttons.quiet(
                Icons.get("close", StudioTheme.px("icon-sm"), "accent-text"),
                title,
                Buttons.Height.COMPACT);
    button.getAccessibleContext().setAccessibleName(title);
    if (index < 0 && !values.isDraft(m)) {
      String result = values.removalResult(m);
      button.setToolTipText(result);
      button.getAccessibleContext().setAccessibleDescription(result);
    }
    button.setFocusable(true);
    button.setName("remove-" + m.name() + "-" + index);
    var shape = addresses.shapeOf(m, index);
    onRowAction(button, shape == null ? new ShapeId(m.name(), index, null) : shape, id);
    track(button, m, index, shape, rowHelp(p(m), m.type()));
    bind(button, "DELETE", id, () -> button.doClick(0));
    return button;
  }

  private JComponent shapeRow(Member m, ShapeId id, String fallbackName, MemberValue geometry) {
    var shape = shapes.shapes().stream().filter(s -> s.id().equals(id)).findFirst();
    String name = shape.map(ElementShapes.Shape::name).orElse(fallbackName);
    int role = shape.map(ElementShapes.Shape::role).orElse(1);
    boolean footprint =
        geometry instanceof MemberValue.BoxValue
            ? addresses.boxFootprint(m, id)
            : addresses.horizontalPath(m);

    var summary = ShapeNumbers.parts(geometry, footprint);
    var record = values.record(m, id.row());
    var level = values.rowLevel(m, id);
    JComponent height = null;
    if (level != null && !values.levelDisplayedInRow(m, id, level)) {
      height = Ui.small(Html.literal(FormValues.levelText(level)), "text-secondary");
      height.setName("shape-level-" + suffix(level.address()));
    }
    JButton remove =
        canEditValues() && (id.row() >= 0 || !m.required()) ? remove(m, id.row()) : null;
    // Only renderSettings builds rows with a shape, and it measures the columns first.
    var top = Objects.requireNonNull(columns).line(name, role, summary, height);
    top.setName("shape-facts-" + id.member() + "-" + id.row());
    var header = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    header.setOpaque(false);
    header.add(top, BorderLayout.CENTER);
    if (remove != null) {
      // GridLayout measures the button even while it is hidden, so showing it cannot move the row.
      var slot = new StudioPanel(new GridLayout(1, 1));
      slot.setOpaque(false);
      slot.add(remove);
      header.add(slot, BorderLayout.LINE_END);
    }
    header.setName("shape-actions-" + id.member() + "-" + id.row());
    var row = new ShapeRowPanel(id);
    row.setFocusable(true);
    row.getAccessibleContext().setAccessibleName(name);
    row.putClientProperty(InspectorGroup.FLUSH, Boolean.TRUE);
    row.setOpaque(false);
    row.setLayout(new BoxLayout(row, BoxLayout.Y_AXIS));
    // The ring is drawn inside the row, so its last line (often a refusal) keeps clear of it. The
    // row fills when current or hovered, so its labels and range hints keep the group's text
    // inset from its edges.
    int inset = InspectorGroup.textInset();
    row.setBorder(
        Ui.pad(0, inset, StudioTheme.px("stroke-focus") + StudioTheme.px("space-2"), inset));
    header.setAlignmentX(Component.LEFT_ALIGNMENT);
    row.add(header);
    if (remove != null) {
      controls.putShapeRemove(id, remove);
      bind(
          row,
          "DELETE",
          id.row() >= 0 ? "inspector.removeRow" : removeSettingAction(m),
          () -> remove.doClick(0));
    }
    row.setName("shape-" + id.member() + "-" + id.row() + "-" + id.field());
    controls.putFocusIfAbsent(m.name(), row);
    var editor = shapeEditor(m, id, name, geometry, footprint);
    var presentation = p(m);
    FormGuidance.describeShape(row, editor, presentation, m.type());
    editor.setAlignmentX(Component.LEFT_ALIGNMENT);
    inputs.trackEdits(editor, m);
    row.add(editor);
    row.add(refusals.row(id, true));
    trackTree(row, m, id.row(), id, rowHelp(presentation, m.type()));
    addShapeRecordFields(row, m, id, record);
    controls.putShapeRow(id, row);
    controls.putAddress(id, row);
    return row;
  }

  /// A shape's row paints its state as a rounded fill and edge inside its Inspector group.
  private final class ShapeRowPanel extends StudioPanel {
    private final ShapeId id;

    ShapeRowPanel(ShapeId id) {
      this.id = id;
    }

    @Override
    public Dimension getMaximumSize() {
      return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    @Override
    protected void paintComponent(Graphics g) {
      if (getClientProperty(ROW_FILL) instanceof String fill)
        InspectorGroup.paintRounded(g, this, StudioTheme.color(fill), null, 0);
    }

    @Override
    protected void paintBorder(Graphics g) {
      super.paintBorder(g);
      boolean focused = id.equals(focusedShape);
      if (!focused && !shapes.hovered().filter(id::equals).isPresent()) return;
      InspectorGroup.paintRounded(
          g,
          this,
          null,
          StudioTheme.color(focused ? "focus-ring" : "border-strong"),
          StudioTheme.px(focused ? "stroke-focus" : "stroke-hairline"));
    }
  }

  private void addShapeRecordFields(
      JPanel row, Member member, ShapeId shape, Map<String, MemberValue> record) {
    if (shape.row() < 0) return;
    // The record appends field descriptions once, even if its controls appear on several shapes.
    for (var field : member.fields()) {
      var inactive = values.unusedWhen(member, field, record);
      if (inactive != null && !record.containsKey(field.name())) continue;
      if (field.type() == MemberType.BOX
          || field.type() == MemberType.POSITIONS
          || (!canEditValues()
              && !record.containsKey(field.name())
              && FormValues.inherited(p(member).field(field.name()), null).isEmpty())) continue;
      fieldRows(row::add, member, shape.row(), field, record.get(field.name()), inactive);
    }
  }

  private JComponent shapeEditor(
      Member m, ShapeId id, String name, MemberValue geometry, boolean footprint) {
    return inputs.shape(
        new MemberShapeInputs.Shape(id, name, geometry, footprint, setUnavailable(m)),
        shapeRows(),
        edit -> {
          if (id.row() < 0) submissions.submit(m, edit, true);
          else saveRecordField(m, edit);
        });
  }

  private MemberShapeInputs.Rows shapeRows() {
    return new MemberShapeInputs.Rows() {
      @Override
      public @Nullable JComponent removePoint(
          ShapeId path, int index, @Nullable ShapeId pointAddress) {
        return canEditValues() && path.row() < 0
            ? MemberForm.this.removePoint(path, index, pointAddress)
            : null;
      }

      @Override
      public void address(@Nullable ShapeId address, JComponent target) {
        controls.putAddress(address, target);
      }
    };
  }

  private JButton removePoint(ShapeId path, int index, @Nullable ShapeId pointAddress) {
    String title = pointAddress == null ? "Remove point" : "Remove point " + (index + 1);
    var button = Buttons.quiet(Icons.get("close"), title, Buttons.Height.COMPACT);
    String action = "inspector.removeRow";
    if (pointAddress == null) {
      // Three-axis paths keep the full path selected in the preview during a point removal.
      onRowAction(button, new ShapeId(path.member(), index, null), path, action);
      return button;
    }
    var lifetime = inputs;
    button.addActionListener(e -> {
      if (lifetime.isOpen()) runAddressAction(pointAddress, action);
    });
    button.setFocusable(true);
    button.putClientProperty("address", pointAddress);
    button.setName("remove-point-" + pointAddress.member() + "-" + index);
    bind(button, "DELETE", action, () -> button.doClick(0));
    return button;
  }

  private static void bind(JComponent owner, String key, String action, Runnable run) {
    bind(owner, KeyStroke.getKeyStroke(key), action, run);
  }

  private static void bind(JComponent owner, KeyStroke key, String action, Runnable run) {
    if (key == null) return;
    owner.getInputMap(WHEN_FOCUSED).put(key, action);
    owner.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(key, action);
    owner
        .getActionMap()
        .put(
            action,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                run.run();
              }
            });
  }

  private void refreshSelectionStrip() {
    if (mountSelection == null) return;
    displayedAddress = shapes.current().orElse(null);
    if (displayedAddress == null) {
      mountSelection.accept(
          Ui.small("Select a shape in the view or in the list", "text-secondary"));
      return;
    }
    // The Inspector header names the element; shape commands stay in the palette and preview keys.
    mountSelection.accept(null);
  }

  private static void gate(JButton button, @Nullable String reason, String label) {
    Buttons.block(button, reason);
    if (reason == null) button.setToolTipText(label);
  }

  private void touch() {
    cancelInheritedSettingFocus();
    lastInteraction = System.nanoTime();
  }

  private void onFormAction(JButton button, String action) {
    var lifetime = inputs;
    button.addActionListener(e -> dispatchFormAction(lifetime, action));
  }

  private void dispatchFormAction(MemberInputs lifetime, String action) {
    if (!lifetime.isOpen()) return;
    touch();
    actions.accept(action);
  }

  private void onRowAction(JButton button, ShapeId address, String action) {
    onRowAction(button, address, address, action);
  }

  private void onRowAction(JButton button, ShapeId address, ShapeId previewAddress, String action) {
    var lifetime = inputs;
    button.addActionListener(e -> {
      if (lifetime.isOpen() && selectAddress(address, previewAddress)) actions.accept(action);
    });
  }

  private ShapeId componentAddress(
      @Nullable Component component, Member member, int row, @Nullable ShapeId shape) {
    if (component instanceof JComponent c) {
      if (c.getClientProperty("address") instanceof ShapeId id) return id;
      if (c.getClientProperty("level") instanceof LevelId id)
        return new ShapeId(id.member(), id.row(), id.field());
    }
    return shape == null ? new ShapeId(member.name(), row, null) : shape;
  }

  private void trackTree(Component c, Member m, int index, @Nullable ShapeId id, String hint) {
    track(
        c,
        m,
        index,
        id,
        c instanceof JComponent child
                && child.getClientProperty("settingHelp") instanceof String description
            ? description
            : hint);
    if (c instanceof Container container)
      for (var child : container.getComponents()) trackTree(child, m, index, id, hint);
  }

  private void track(Component c, Member m, int index, @Nullable ShapeId id, String hint) {
    guidance.reserve(hint);
    var lifetime = inputs;
    c.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent e) {
            if (!lifetime.isOpen()) return;
            focusedShape = id;
            highlight();
            // Regaining focus is not navigation: the user may be working on a stop that made
            // a different row current while this field still held keyboard focus.
            boolean restored = givenFocus == c;
            givenFocus = null;
            if (restored) finishInheritedFocus(c);
            boolean returned =
                e.isTemporary()
                    || switch (e.getCause()) {
                      case ACTIVATION, ROLLBACK, UNEXPECTED -> true;
                      default -> false;
                    };
            if (!restored && !returned) selectAddress(componentAddress(c, m, index, id));
            shapes.hover(id, MemberForm.this);
            guidance.show(hint);
          }

          @Override
          public void focusLost(FocusEvent e) {
            if (!lifetime.isOpen()) return;
            focusedShape = null;
            highlight();
            if (id != null && shapes.hovered().filter(id::equals).isPresent())
              shapes.hover(null, MemberForm.this);
          }
        });
    c.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseEntered(MouseEvent e) {
            if (!lifetime.isOpen()) return;
            guidance.show(hint);
            if (id != null) shapes.hover(id, MemberForm.this);
          }

          @Override
          public void mouseExited(MouseEvent e) {
            if (!lifetime.isOpen()) return;
            if (id != null && shapes.hovered().filter(id::equals).isPresent())
              shapes.hover(null, MemberForm.this);
          }

          @Override
          public void mousePressed(MouseEvent e) {
            if (!lifetime.isOpen()) return;
            cancelInheritedSettingFocus();
            givenFocus = null;
            selectAddress(componentAddress(c, m, index, id));
            if (id != null && !c.isFocusable() && SwingUtilities.isLeftMouseButton(e)) {
              var row = controls.shapeRow(id);
              if (row != null) requestFocus.test(row);
            }
          }
        });
  }

  private void shapeChanged(ElementShapes model, Object source) {
    highlight();
    var oldSelection = lastSelection;
    var current = model.current().orElse(null);
    boolean changed = !Objects.equals(oldSelection, current);
    lastSelection = current;
    if (!Objects.equals(displayedAddress, current)) refreshSelectionStrip();
    if (source == this || source == model) return;
    if (!changed && source != ElementShapes.SelectionOrigin.CANVAS) return;
    if (current == null || !selectAddress(current)) {
      commands.target(null);
      return;
    }
    var geometry = addresses.geometryAt(current);
    var row = geometry == null ? controls.address(current) : controls.shapeRow(geometry.id());
    if (row != null) {
      showShapeTab.run();
      revealAfterLayout(row, false);
    }
  }

  private boolean selectAddress(ShapeId id) {
    return selectAddress(id, id);
  }

  private boolean selectAddress(ShapeId address, ShapeId previewAddress) {
    var selection = commands.at(address);
    if (selection == null) return false;
    selectTarget(selection, previewAddress);
    return true;
  }

  private void selectTarget(FormCommands.ActionTarget selection, ShapeId previewAddress) {
    commands.target(selection);
    var member = selection.member();
    boolean level = values.levelAt(member, previewAddress) != null;
    select(previewAddress, level || addresses.geometryAt(member, previewAddress, false) != null);
  }

  /// Reaching a whole setting or a whole list that is no shape (the shape choice, a slope, the
  /// heading of the pads) is not a change of place: the shape being worked on stays current, with
  /// its strip and grips. That includes the link that starts drawing a new row.
  private void select(ShapeId id, boolean place) {
    if (!place && id.row() < 0 && id.field() == null && shapes.currentShape().isPresent()) return;
    shapes.select(id, this);
  }

  public boolean runAddressAction(ShapeId address, String action) {
    if (disposed) return false;
    var target = commands.at(address);
    if (target == null) return false;
    if (picker != null) render();
    selectTarget(target, address);
    if ("inspector.editWithKeys".equals(action)) {
      // This address selects the grip's shape. The workspace command owns the focus transfer.
      if (!acceptsCommands()
          || !commands.canSet(target.member())
          || gripFocusReason == null
          || gripFocusReason.get() != null) return false;
    } else if (!canRunAction(action)) return false;
    actions.accept(action);
    return true;
  }

  private void highlight() {
    var geometry = addresses.geometryAt(shapes.current().orElse(null));
    var selected = geometry == null ? null : geometry.id();
    var hover = shapes.hovered().orElse(null);
    // With one shape, the shape is the element, which the selection already marks. A fill there
    // only read as a slab behind the rows.
    boolean several = shapes.shapes().size() > 1;
    controls.forEachShapeRow((id, row) -> {
      boolean current = id.equals(selected);
      boolean hovered = id.equals(hover);
      var remove = controls.shapeRemove(id);
      if (remove != null) remove.setVisible(current || hovered || id.equals(focusedShape));
      row.putClientProperty(
          ROW_FILL, hovered ? "surface-hover" : current && several ? "surface-selected" : null);
      row.repaint();
    });
  }

  private void inputChanged(Member member, @Nullable Component field) {
    if (rendering && submissions.submits(field)) return;
    if (!rendering) cancelInheritedSettingFocus();
    if ((field == null || !submissions.submits(field)) && !submissions.keepsSave(member))
      write.edited(member.name());
    inputChanged.run();
  }

  private void change(Member m, @Nullable MemberValue next, boolean structural) {
    submissions.submit(m, MemberInputs.Edit.setting(m, next), structural);
  }

  private EditSubmissions.Outcome submissionOutcome() {
    return new EditSubmissions.Outcome() {
      @Override
      public boolean accepting(Member member, @Nullable MemberValue next) {
        return !disposed
            && !rendering
            && canEditValues()
            && editAvailability.unavailable(member.name(), next == null) == null;
      }

      @Override
      public void writingChanged() {
        inputs.files.writingChanged();
        if (!write.pending()) retryPictures();
      }

      @Override
      public boolean staging() {
        return setup.staging();
      }

      @Override
      public boolean queues() {
        return queues.getAsBoolean();
      }

      @Override
      public void staged(MemberInputs.Edit edit, Member member, boolean structural) {
        if (edit.text() != null || edit.kit() != null)
          setup.accepted(MemberInputs.fieldName(edit.address()));
        stageChange(member, edit.value(), structural, edit.address());
      }

      @Override
      public void held(MemberInputs.Edit edit, Member member, boolean structural) {
        holdDraft(edit, member, structural);
      }

      @Override
      public void accepted(EditSubmissions.Accepted accepted) {
        applyChange(accepted);
      }

      @Override
      public void settled(MemberInputs.Edit edit, boolean applied) {
        if (inheritedRequest != null && !inheritedRequest.keepAfter(edit, applied))
          inheritedRequest = null;
        // A refused list now has every field, so its note must not ask for one.
        if (!applied) refreshDraftNote(edit.address().member());
      }

      @Override
      public void refused(String message) {
        guidance.show(message);
      }

      @Override
      public void reverted() {
        if (!disposed) showDesignValues();
      }
    };
  }

  /// Builds the controls again from the values the form has, none of which a refused save changed.
  private void showDesignValues() {
    var focus = captureStructuralFocus();
    var displaced = DisplacedFocus.before(focus.owner(), body);
    render(picker == null ? null : picker.state(), focus.inheritedInput());
    if (focus.insideForm()) restoreFocus(focus.control(), displaced);
    else displaced.close();
  }

  private void stageChange(
      Member m, @Nullable MemberValue next, boolean structural, ShapeId address) {
    commands.expireShortenedList(m, next);
    values.put(m, next);
    refusals.clear(address);
    if (structural) {
      rebuildLocalShapes();
      render();
      focusAfterLayout(controls.focus(m.name()));
    }
    setup.updateActions();
  }

  private void applyChange(EditSubmissions.Accepted accepted) {
    var m = accepted.member();
    var next = accepted.value();
    // The existing controls are bound to the values before this save is applied.
    var focus = accepted.structural() ? captureStructuralFocus() : null;
    boolean removedPoints = shortenedPath(m, next);
    commands.expireShortenedList(m, next);
    acceptValue(accepted);
    if (focus != null) refreshAfterStructuralChange(m, next, removedPoints, focus);
  }

  private void acceptValue(EditSubmissions.Accepted accepted) {
    var m = accepted.member();
    if (accepted.field() != null) ValueControl.accept(accepted.field(), accepted.text());
    values.put(m, accepted.value());
    if (values.isDraft(m)) endDraft(m, SettingDraft.Ending.SAVED);
    refusals.clear(accepted.address());
    ValueControl.refreshDesignUndo(controls.focus(m.name()));
    // cellBlock is true only where there are cell controls.
    if (accepted.field() != null && cellBlock(m))
      Objects.requireNonNull(cellControls).blockSaved(accepted.field());
  }

  private boolean shortenedPath(Member member, @Nullable MemberValue next) {
    return addresses.horizontalPath(member)
        && next instanceof MemberValue.PositionsValue positions
        && positions.points().size() < values.rowCount(member);
  }

  private record StructuralFocus(
      @Nullable Component owner,
      boolean insideForm,
      @Nullable FocusedControl control,
      InheritedSettingRequest.@Nullable Input inheritedInput) {}

  private StructuralFocus captureStructuralFocus() {
    var owner = focusOwner();
    // Unnamed controls, including the reset button, can own focus without a matching destination.
    return new StructuralFocus(
        owner, owner != null && controls.owns(owner), captureFocus(owner), captureInheritedInput());
  }

  private void refreshAfterStructuralChange(
      Member m, @Nullable MemberValue next, boolean removedPoints, StructuralFocus focus) {
    if (localShapes) rebuildLocalShapes();
    if (removedPoints) resetPointSelection(m);
    var displaced = DisplacedFocus.before(focus.owner(), body);
    render(null, focus.inheritedInput());
    var matching = structuralFocusDestination(m, removedPoints, focus.control());
    var target = m.name().equals(requestedFocus) ? controls.focus(requestedFocus) : matching;
    if (target == null && next == null && focus.insideForm())
      target = controls.focusOrDefault(m.name(), controls.addSetting());
    restoreFocus(focus.control(), displaced, matching, target);
  }

  private @Nullable JComponent structuralFocusDestination(
      Member m, boolean removedPoints, @Nullable FocusedControl focused) {
    if (focused == null) return null;
    var target = focused.target();
    if (removedPoints && target.pointInPath() && addresses.pathPoint(m, target.address()))
      return controls.address(target.row());
    return controls.focusDestination(target);
  }

  private void resetPointSelection(Member member) {
    var path = new ShapeId(member.name(), -1, null);
    shapes
        .current()
        .filter(id -> addresses.pathPoint(member, id))
        .ifPresent(id -> shapes.select(path, this));
  }

  private void rebuildLocalShapes() {
    shapes.rebuild(
        values.declarations(), (m, s) -> s ? p(m).singularLabel() : p(m).label(), m -> p(m)::level);
  }

  private void focus(JComponent c) {
    focus(c, null);
  }

  private void focus(JComponent c, @Nullable FieldSelection selection) {
    c.scrollRectToVisible(new Rectangle(0, 0, c.getWidth(), c.getHeight()));
    givenFocus = c;
    var request = inheritedRequestAt(c);
    if (c instanceof JTextField field) {
      if (request != null && (request.wantsFocus() || selection != null)) request.prepare(field);
      else if (selection != null) {
        var lifetime = inputs;
        selection.restoreOnFocus(field, () -> lifetime.isOpen() && controls.owns(field));
      }
    }
    if (request != null) request.requesting(c);
    if (!requestFocus.test(c)) {
      givenFocus = null;
      if (request != null) request.leave();
    } else if (c.isFocusOwner()) finishInheritedFocus(c);
  }

  private @Nullable InheritedSettingRequest inheritedRequestAt(@Nullable Component target) {
    var request = inheritedRequest;
    return request != null
            && request.isWritten()
            && target == controls.focus(request.address().member())
        ? request
        : null;
  }

  private void finishInheritedFocus(@Nullable Component target) {
    var request = inheritedRequestAt(target);
    if (request != null) request.leave();
  }

  private void releaseInheritedField() {
    var request = inheritedRequest;
    if (request != null && request.prepared() != null && controls.owns(request.prepared()))
      request.restoreFocusPolicy();
  }

  private void focusAfterLayout(@Nullable JComponent c) {
    revealAfterLayout(c, true);
  }

  private void revealAfterLayout(@Nullable JComponent c, boolean takeFocus) {
    revealAfterLayout(c, takeFocus, () -> true, null);
  }

  private void revealAfterLayout(
      @Nullable JComponent c,
      boolean takeFocus,
      BooleanSupplier focusAvailable,
      @Nullable FieldSelection selection) {
    if (c == null) return;
    SwingUtilities.invokeLater(() -> {
      if (disposed || !controls.owns(c)) return;
      if (takeFocus) {
        if (!focusAvailable.getAsBoolean()) return;
        focus(c, selection);
      } else c.scrollRectToVisible(new Rectangle(c.getSize()));
      if (c.getWidth() == 0 || c.getHeight() == 0) {
        c.addComponentListener(
            new ComponentAdapter() {
              @Override
              public void componentResized(ComponentEvent event) {
                if (c.getWidth() == 0 || c.getHeight() == 0) return;
                c.removeComponentListener(this);
                if (!disposed && controls.owns(c))
                  c.scrollRectToVisible(new Rectangle(0, 0, c.getWidth(), c.getHeight()));
              }
            });
      }
      if (takeFocus && c == controls.focus(requestedFocus)) requestedFocus = null;
    });
  }

  private void showPicker(String query) {
    render(new SettingPicker.State(query, null), captureInheritedInput());
    if (picker != null) focus(picker.search);
  }

  private void mountPicker(List<Member> unset, SettingPicker.State disclosure) {
    if (headerAction != null) headerAction.accept(null);
    var lifetime = inputs;
    picker =
        new SettingPicker(
            unset,
            presentation,
            this::settingChoice,
            disclosure,
            shown -> {
              if (lifetime.isOpen() && picker != null) choose(shown.member());
            },
            () -> {
              if (!lifetime.isOpen() || picker == null) return;
              render();
              if (controls.addSetting() != null) focus(controls.addSetting());
            });
    body.add(Ui.column(0, picker), BorderLayout.NORTH);
  }

  /// Decides, from the form's current state, what choosing `member` will do. The picker shows this
  /// value before the choice and `choose` performs exactly it.
  SettingChoice settingChoice(Member m) {
    if (cellControls != null && inPlaceOnly(m) && canAddSetting(m))
      return new SettingChoice.AdoptInPlace(m);
    if (!values.siteSettings() && value(m) == null && FormValues.inherited(p(m), null).isPresent())
      return new SettingChoice.OverrideInherited(
          m, p(m).inherits().orElseThrow(), p(m).inheritedValue().orElseThrow());
    if (values.visible(m)) return new SettingChoice.RevealExisting(m);
    if (drawing != null && ShapeAddresses.draws(m) && p(m).defaultValue().isEmpty())
      return new SettingChoice.StartDrawing(m);
    return draftChoice(m);
  }

  private SettingChoice draftChoice(Member m) {
    var initial =
        values.siteSettings() && FormValues.scalar(m.type())
            ? null
            : p(m).initial(m.type(), m.words());
    // An empty properties record is not a value the engine accepts, so it opens a draft too.
    return initial == null
            || initial instanceof MemberValue.TextValue text && text.text().isEmpty()
            || initial instanceof MemberValue.PropertiesValue properties
                && properties.entries().isEmpty()
        ? new SettingChoice.OpenDraft(m)
        : MemberCollections.isList(initial) && FormValues.rowCount(initial) == 0
            ? new SettingChoice.StartList(m, initial)
            : new SettingChoice.WriteStarting(m, initial);
  }

  private void choose(@Nullable Member m) {
    if (m == null || !canChooseSetting(m)) return;
    var owner = focusOwner();
    selectAddress(new ShapeId(m.name(), -1, null));
    switch (settingChoice(m)) {
      case SettingChoice.AdoptInPlace adopt -> {
        // Adoption has one possible value. Until the print is applied, its absence is
        // authoritative.
        requestedFocus = m.name();
        change(m, new MemberValue.TextValue("in_place"), true);
      }
      case SettingChoice.OverrideInherited override ->
          writeInheritedSetting(m, override.value(), owner);
      case SettingChoice.RevealExisting reveal -> {
        render();
        var target = controls.focus(m.name());
        if (target != null) focusAfterLayout(target);
      }
      case SettingChoice.StartDrawing draw -> {
        requestedFocus = m.name();
        render();
        // settingChoice offers drawing only with a drawing tool.
        var tool = Objects.requireNonNull(drawing);
        String reason = tool.addReason(m.name());
        if (reason == null) tool.add(m.name());
        else guidance.show(reason);
      }
      case SettingChoice.StartList list -> {
        requestedFocus = m.name();
        openDraft(m, list.empty());
      }
      case SettingChoice.OpenDraft open -> {
        requestedFocus = m.name();
        openDraft(m, null);
      }
      case SettingChoice.WriteStarting start -> {
        requestedFocus = m.name();
        openDraft(m, start.initial());
        change(m, start.initial(), true);
      }
    }
  }

  private void writeInheritedSetting(Member member, MemberValue value, @Nullable Component owner) {
    if (inheritedRequest != null) inheritedRequest.retire();
    var edit = MemberInputs.Edit.setting(member, value);
    inheritedRequest = new InheritedSettingRequest(member, edit);
    if (owner == null || picker != null && picker.isAncestorOf(owner))
      inheritedRequest.focusFrom(owner);
    render();
    submissions.submit(member, edit, true);
  }

  private boolean canChooseSetting(Member member) {
    return !disposed
        && !write.pending()
        && setUnavailable(member) == null
        && values.applies(member);
  }

  /// Opens the setting and writes nothing. A null `initial` opens an empty field.
  private void openDraft(Member member, @Nullable MemberValue initial) {
    values.startDraft(new SettingDraft(member, values.written(member), initial, p(member)));
    render();
    focusAfterLayout(controls.focus(member.name()));
  }

  /// Shows an edit that cannot be saved yet, and what it still needs.
  private void holdDraft(MemberInputs.Edit edit, Member m, boolean structural) {
    // Only a list is held.
    var next = Objects.requireNonNull(edit.value());
    var open = values.draft(m);
    if (open != null && next.equals(open.base())) {
      whenInputSettles(
          edit,
          () -> {
            if (values.draft(m) == open) endDraft(m, SettingDraft.Ending.CANCELED);
          });
      return;
    }
    int rows = values.rowCount(m);
    boolean removedPoints = shortenedPath(m, next);
    commands.expireShortenedList(m, next);
    var held =
        open == null ? new SettingDraft(m, values.written(m), next, p(m)) : open.showing(next);
    values.startDraft(held);
    if (!structural && open != null) {
      refreshDraftNote(m.name());
      return;
    }
    whenInputSettles(
        edit,
        () -> {
          if (values.draft(m) != held) return;
          refreshAfterStructuralChange(m, next, removedPoints, captureStructuralFocus());
          if (FormValues.rowCount(next) > rows) focusAfterLayout(missingField(m, next));
        });
  }

  /// A text field saves while focus is leaving it. Rebuilding then would take away the field that
  /// focus is going to.
  private void whenInputSettles(MemberInputs.Edit edit, Runnable show) {
    if (edit.text() == null) show.run();
    else
      SwingUtilities.invokeLater(() -> {
        if (!disposed) show.run();
      });
  }

  /// The first field the last row still needs.
  private @Nullable JComponent missingField(Member m, MemberValue next) {
    var gaps = values.gaps(m, next);
    if (gaps.isEmpty() || gaps.getLast().row() != FormValues.rowCount(next) - 1) return null;
    var gap = gaps.getLast();
    return controls.address(new ShapeId(m.name(), gap.row(), gap.fields().getFirst().name()));
  }

  private String draftText(Member m) {
    var p = p(m);
    if (values.rowCount(m) == 0) return "Not saved yet. Add to the list to save it.";
    var text = new StringBuilder("Not saved yet.");
    for (var gap : values.gaps(m, value(m))) {
      var fields = gap.fields().stream().map(field -> p.field(field.name()).label()).toList();
      text.append(' ').append(p.rowName(gap.row())).append(" needs ");
      text.append(String.join(", ", fields)).append('.');
    }
    return text.toString();
  }

  private void refreshDraftNote(String member) {
    var draft = values.drafts().stream().filter(d -> d.member().name().equals(member)).findFirst();
    var note = draftNotes.get(member);
    if (note != null && draft.isPresent()) note.setText(draftText(draft.get().member()));
  }

  private void draftNote(List<Component> rows, Member m) {
    if (!values.isDraft(m)) return;
    var note = note(draftText(m));
    note.setName("draft-note-" + m.name());
    draftNotes.put(m.name(), note);
    rows.add(note);
  }

  public boolean canRunAction(String id) {
    return currentCommand(id) != null;
  }

  public @Nullable String actionName(String id) {
    var action = actionChoice(id);
    return action == null ? null : action.label();
  }

  public void runAction(String id) {
    var command = currentCommand(id);
    if (command != null) command.run();
  }

  private boolean acceptsCommands() {
    return !disposed && !rendering && picker == null && !write.pending();
  }

  private @Nullable Runnable currentCommand(String id) {
    if (!acceptsCommands()) return null;
    var action = actionChoice(id);
    return action == null ? null : action.resolve().get();
  }

  private FormCommands.@Nullable FormAction actionChoice(String id) {
    var recovery = readOnlyAction;
    if (recovery != null && id.equals(recovery.getActionCommand()))
      return FormCommands.FormAction.ready(() -> recovery.doClick(0));
    if (id.equals(addSettingAction()))
      return FormCommands.FormAction.ready(setup.needed() ? setup::start : () -> showPicker(""))
          .when(() -> controls.addSetting() != null);
    if (id.equals(ADOPT_ACTION))
      return FormCommands.FormAction.ready(
              "Adopt matching blocks", setup.needed() ? setup::start : () -> choose(inlineAdoption))
          .when(() -> inlineAdoption != null && controls.adoptSetting() != null);
    return switch (id) {
      case "inspector.saveRequiredSiteSettings" ->
          FormCommands.FormAction.ready(setup::save).when(setup::ready);
      case "inspector.cancelRequiredSiteSettings" ->
          FormCommands.FormAction.ready(setup::cancel).when(setup::staging);
      default -> commands.choice(id);
    };
  }

  private FormCommands.Edits commandEdits() {
    return new FormCommands.Edits() {
      @Override
      public void change(Member member, @Nullable MemberValue next) {
        MemberForm.this.change(member, next, true);
      }

      @Override
      public void changeField(FormCommands.ActionTarget target, @Nullable MemberValue next) {
        // A list command reports its save against the setting. A field input has its own refusal
        // row.
        var member = target.member();
        saveRecordField(member, target.address(), MemberInputs.Edit.setting(member, next));
      }

      @Override
      public void endDraft(Member member, SettingDraft.Ending ending) {
        MemberForm.this.endDraft(member, ending);
      }

      @Override
      public @Nullable ReferenceList activeReference() {
        return inputs.references.active();
      }

      @Override
      public @Nullable Runnable fileCommand(Member member, String id) {
        return inputs.files.command(member.name(), id);
      }

      @Override
      public void targeted() {
        touch();
        inputs.references.clearTarget();
      }
    };
  }

  /// The one place a draft ends. Each ending's effect on typed text and focus is stated on
  /// [SettingDraft].
  private void endDraft(Member member, SettingDraft.Ending ending) {
    // Every caller ends a draft that is there.
    draftEnded(Objects.requireNonNull(values.takeDraft(member)), ending);
  }

  private void draftEnded(SettingDraft ended, SettingDraft.Ending ending) {
    switch (ending) {
      case SAVED, ELEMENT_GONE -> {}
      case CANCELED -> {
        inputChanged(ended.member(), null);
        render();
        var target =
            ended.base() == null ? controls.addSetting() : controls.focus(ended.member().name());
        if (target != null) focus(target);
      }
      case SUPERSEDED ->
          guidance.show(
              "The design changed. Studio closed the unsaved "
                  + p(ended.member()).label()
                  + " field.");
    }
  }

  private void restore(MemberForm previous) {
    var owner = focusOwner();
    var focused = previous.captureFocus(owner);
    // The host removes the predecessor after this form is built, which displaces its focus.
    var displaced = DisplacedFocus.before(owner, previous);
    if (editable()) setup.restore(previous.setup, previous.values);
    submissions.carry(previous.submissions, previous.controls::focusDestination);
    restoreDraft(previous);
    commands.restore(previous.commands, previous.values);
    requestedFocus = previous.requestedFocus;
    inheritedRequest = previous.inheritedRequest;
    if (inheritedRequest != null) {
      previous.observeInheritedReplacement(owner);
      // Its save callback can still settle the write. The successor now owns focus cleanup.
      previous.inheritedFocusTransferred = true;
    }
    lastInteraction = previous.lastInteraction;
    render(
        previous.picker == null ? null : previous.picker.state(), previous.captureInheritedInput());
    restoreFocus(focused, displaced);
  }

  private void observeInheritedReplacement(@Nullable Component owner) {
    // The successor takes over only a request that is there.
    var request = Objects.requireNonNull(inheritedRequest);
    var field =
        !disposed && requestedFocus == null ? controls.focus(request.address().member()) : null;
    request.replacing(field, owner, body);
  }

  private void restoreDraft(MemberForm previous) {
    if (!canEditValues()) return;
    for (var draft : previous.values.drafts()) restoreDraft(draft);
  }

  private void restoreDraft(SettingDraft addition) {
    var member = values.matchingMember(addition.member());
    var carried =
        addition.carry(
            member,
            member == null ? null : p(member),
            member == null ? null : values.written(member),
            member != null && values.applies(member));
    switch (carried) {
      case SettingDraft.Carry.Continues(var next) -> values.startDraft(next);
      case SettingDraft.Carry.Ended(var ending) -> draftEnded(addition, ending);
    }
  }

  private static @Nullable Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private record FocusedControl(
      RenderedControls.FocusTarget target,
      @Nullable FieldSelection selection,
      FormValues.@Nullable TextBinding binding,
      FieldRefusals.@Nullable RejectedText refusal) {}

  private @Nullable FocusedControl captureFocus(@Nullable Component owner) {
    var target = controls.focusTarget(owner);
    if (target == null) return null;
    var binding = values.textBinding(target.address());
    if (!(owner instanceof JTextField field))
      return new FocusedControl(target, null, binding, null);
    return new FocusedControl(
        target,
        new FieldSelection(field),
        binding,
        target.address() == null ? null : refusals.rejected(target.address(), field, siteBounds));
  }

  private void restoreFocus(@Nullable FocusedControl focused, DisplacedFocus displaced) {
    var destination = restoredDestination(focused);
    var target = destination;
    if (picker == null && requestedFocus != null)
      target = controls.focusOrDefault(requestedFocus, destination);
    restoreFocus(focused, displaced, destination, target);
  }

  private void restoreFocus(
      @Nullable FocusedControl focused,
      DisplacedFocus displaced,
      @Nullable JComponent matching,
      @Nullable JComponent target) {
    try {
      revealRestored(focused, displaced, matching, target);
    } finally {
      // Queued after the reveal, so the handoff stays open until that request is made.
      SwingUtilities.invokeLater(displaced::close);
    }
  }

  private void revealRestored(
      @Nullable FocusedControl focused,
      DisplacedFocus displaced,
      @Nullable JComponent matching,
      @Nullable JComponent target) {
    var request = inheritedRequest;
    var inherited = inheritedFocusDestination(request);
    if (inherited != null) target = inherited;
    if (target == null || !target.isEnabled()) return;
    FieldSelection selection = null;
    if (target == matching && target instanceof JTextField field) {
      // A control matches only a captured focus.
      selection = restoreText(Objects.requireNonNull(focused), field);
      // The picker may have carried a draft into this field before restoring focus.
      if (selection == null && inheritedRequestAt(field) != null)
        selection = new FieldSelection(field);
    }
    BooleanSupplier focusAvailable =
        inherited == null || request == null ? displaced : request::canTakeFocus;
    revealAfterLayout(target, true, focusAvailable, selection);
  }

  private @Nullable JComponent inheritedFocusDestination(
      @Nullable InheritedSettingRequest request) {
    if (request == null || !request.isWritten() || !request.canTakeFocus()) return null;
    var target = controls.focus(request.address().member());
    if (target != null && target.isEnabled()) return target;
    request.leave();
    return null;
  }

  private @Nullable JComponent restoredDestination(@Nullable FocusedControl focused) {
    if (focused == null) return null;
    var target = focused.target();
    // A point's address names one of the form's settings, so its focus has a binding.
    if (target.pointInPath()
        && !Objects.requireNonNull(focused.binding()).matches(values.textBinding(target.address())))
      return controls.address(target.row());
    return controls.focusDestination(target);
  }

  private @Nullable FieldSelection restoreText(FocusedControl focused, JTextField field) {
    var selection = focused.selection();
    if (selection == null) return null;
    var address = focused.target().address();
    var binding = focused.binding();
    if (binding != null) {
      if (!binding.matches(values.textBinding(address))) return null;
      if (field.isEnabled() && field.isEditable()) {
        if (!selection.matches(field)) field.setText(selection.spelling());
        restoreRefusal(address, field, focused.refusal());
      }
    }
    return selection.apply(field) ? selection : null;
  }

  private void restoreRefusal(
      @Nullable ShapeId address, JTextField field, FieldRefusals.@Nullable RejectedText saved) {
    // Only a focus with an address has rejected text.
    if (address == null || saved == null || !Objects.equals(siteBounds, saved.bounds())) return;
    var number = EditSubmissions.numberOf(field);
    if (number != null) {
      // A level's live range runs when its text is restored, using the successor's reachability.
      if ((!saved.submission() && values.levelAt(address) != null)
          || number.invalidMessage() != null) return;
      number.setInvalidMessage(saved.message());
    }
    refusals.restore(address, field, saved);
  }
}
