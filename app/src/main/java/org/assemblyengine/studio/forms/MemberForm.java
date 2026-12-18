package org.assemblyengine.studio.forms;

import static org.assemblyengine.studio.forms.FormGuidance.besideDescription;
import static org.assemblyengine.studio.forms.FormGuidance.note;
import static org.assemblyengine.studio.forms.MemberInputs.suffix;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingValue;
import org.assemblyengine.studio.serve.WorkspaceClient.ValueSource;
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
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.kit.BoxField;
import org.assemblyengine.studio.ui.kit.CoordinateField;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;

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

  public record Submission(boolean applied, String inlineError) {
    public static final Submission APPLIED = new Submission(true, null);
    public static final Submission NOT_APPLIED = new Submission(false, null);
  }

  /// Candidates and their presentation are installed together before any reference control.
  public record References(
      List<String> elements,
      Map<String, ReferenceList.Reference> details,
      SettingPictures pictures,
      BiFunction<Consumer<String>, Runnable, Registration> picker) {
    public References {
      elements = List.copyOf(elements);
      details = Map.copyOf(details);
      Objects.requireNonNull(pictures);
    }

    public References(List<String> elements) {
      this(elements, Map.of(), SettingPictures.NONE, null);
    }
  }

  /// Parts of the element view that affect which controls the first render builds.
  public record ElementControls(
      CellControls cells,
      JButton readOnlyAction,
      ChoiceRepair choiceRepair,
      Span siteBounds,
      Supplier<String> gripFocusReason,
      Consumer<JButton> headerAction,
      Consumer<JComponent> selectionStrip,
      EditAvailability edits) {

    /// A form outside the element view has no host controls except an optional read-only action.
    static ElementControls site(JButton readOnlyAction) {
      return new ElementControls(
          null, readOnlyAction, null, null, null, null, null, EditAvailability.ALL);
    }
  }

  /// The bound declaration may support setting and removing a value independently.
  @FunctionalInterface
  public interface EditAvailability {
    EditAvailability ALL = (member, remove) -> null;

    String unavailable(String member, boolean remove);
  }

  private static final class SiteSetup {
    final SubmitFirstSettings submit;
    final List<Member> required;
    final Set<String> invalid = new HashSet<>();
    boolean open;
    boolean created;
    JButton save;
    JButton cancel;
    JLabel refusal;
    JLabel progress;

    SiteSetup(List<Member> required, SubmitFirstSettings submit) {
      this.required = required;
      this.submit = submit;
    }
  }

  private final List<Member> members;
  private final String readOnly;
  private final Submit submit;
  private final Consumer<String> actions;
  private final MemberPresentation.Provider presentation;
  private final ElementShapes shapes;
  private final ShapeDrawing drawing;
  private final Predicate<JComponent> requestFocus;
  private JComponent givenFocus;
  private final boolean localShapes;
  private final Map<String, MemberValue> values = new LinkedHashMap<>();
  private final Map<String, MemberPresentation> labels = new HashMap<>();
  private final Map<String, JComponent> focusTargets = new HashMap<>();
  private final Map<ShapeId, Refusal> errors = new LinkedHashMap<>();
  private Prose saveStatus;
  private JPanel saveRow;
  private JButton cancelSave;
  private String savingMember;
  private ShapeId changeAddress;
  private SubmittedInput submittedInput;

  /// The submitted spelling identifies a save even when a relayout replaces its text field.
  private final class SubmittedInput {
    final FocusTarget target;
    final String text;
    JTextField field;

    SubmittedInput(FocusTarget target, JTextField field) {
      this.target = target;
      this.field = field;
      text = field.getText();
    }

    void rebind(JTextField replacement) {
      var previous = field;
      boolean focused = previous.isFocusOwner();
      var lifetime = inputs;
      // Replace the target before copying the text. Its document events belong to this save.
      field = replacement;
      var selection = ValueControl.restoreSaveInput(previous, replacement);
      if (focused && selection != null)
        selection.restoreOnFocus(replacement, () -> lifetime.isOpen() && field == replacement);
    }

    void cancelWith(Runnable cancel) {
      ValueControl.cancelPendingSave(field, text, cancel);
    }

    NumberField number() {
      return numberOf(field);
    }

    boolean isCurrent() {
      return text.equals(field.getText());
    }
  }

  private static final class Refusal {
    final JPanel row;
    final Prose text;
    private JTextField source;
    private String spelling;
    private boolean submission;

    Refusal(JPanel row, Prose text) {
      this.row = row;
      this.text = text;
    }

    void show(String message) {
      show(message, null, false);
    }

    void show(String message, JTextField source, boolean submission) {
      this.source = message == null ? null : source;
      spelling = this.source == null ? null : source.getText();
      this.submission = submission;
      text.setText(message);
      text.setToolTipText(message);
      text.getAccessibleContext().setAccessibleName(message);
      text.setVisible(message != null);
      row.setVisible(message != null);
    }

    RejectedText forField(JTextField field, Span bounds) {
      // A refusal can share a row with other fields, but it belongs to one spelling.
      return field == source && field.getText().equals(spelling)
          ? new RejectedText(text.getText(), bounds, submission)
          : null;
    }
  }

  private final Map<ShapeId, JComponent> addressTargets = new HashMap<>();
  private final Map<ShapeId, JPanel> shapeRows = new HashMap<>();
  private final Map<ShapeId, JButton> shapeRemoves = new HashMap<>();
  private ShapeId lastSelection;
  private ShapeId focusedShape;
  private ShapeSummary columns;
  private final List<Runnable> drawGates = new ArrayList<>();
  private final FormGuidance guidance = new FormGuidance();
  private Runnable unsubscribe = () -> {};
  private final JPanel body = new StudioPanel(new BorderLayout());

  /// The address is the Inspector's exact selection. Its preview geometry may have another address.
  private record ActionTarget(Member member, ShapeId address) {
    int row() {
      return address.row();
    }

    boolean existsIn(MemberValue value) {
      if (row() < 0) return row() == -1 && address.field() == null;
      return hasRow(value) && (address.field() == null || field() != null);
    }

    boolean hasRow(MemberValue value) {
      return row() >= 0 && row() < rowCount(value);
    }

    Member.Field removableField(MemberValue value) {
      var field = field();
      return field != null && !field.required() && recordAt(value, row()).containsKey(field.name())
          ? field
          : null;
    }

    Member.Field missingShapeField(MemberValue value) {
      var field = field();
      return field != null
              && spatialType(field.type())
              && value instanceof MemberValue.RecordsValue
              && hasRow(value)
              && !recordAt(value, row()).containsKey(field.name())
          ? field
          : null;
    }

    private Member.Field field() {
      return address.field() == null ? null : declaredField(member, address.field());
    }
  }

  private ActionTarget activeTarget;
  private Runnable showShapeTab = () -> {};
  private MemberInputs inputs;
  private References references;
  private Supplier<String> gripFocusReason;
  private Span siteBounds;
  private final Consumer<JComponent> mountSelection;
  private ShapeId displayedAddress;
  private final Map<String, SettingValue> siteValues;
  private final SiteSetup setup;
  private long lastInteraction;
  private final Map<String, Integer> inputChanges = new HashMap<>();
  private int inputVersion;
  private Runnable inputChanged = () -> {};
  private final JButton readOnlyAction;
  private ChoiceRepair choiceRepair;
  private boolean pending;
  private boolean rendering;
  private boolean disposed;
  private SettingPicker picker;
  private JButton addSetting;
  private final Consumer<JButton> headerAction;

  private SettingDraft draft;
  private InheritedSettingRequest inheritedRequest;
  private boolean inheritedFocusTransferred;
  private String requestedFocus;

  public MemberForm(
      List<Member> members,
      List<String> elements,
      String readOnly,
      Submit submit,
      Consumer<String> actions) {
    this(members, elements, readOnly, submit, actions, MemberPresentation::fallback, null, null);
  }

  public MemberForm(
      List<Member> members,
      List<String> elements,
      String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      ElementShapes shapes,
      ShapeDrawing drawing) {
    this(members, elements, readOnly, submit, actions, presentation, shapes, drawing, null);
  }

  /// @param requestFocus optional replacement for AWT focus requests in a test without a window
  public MemberForm(
      List<Member> members,
      List<String> elements,
      String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      ElementShapes shapes,
      ShapeDrawing drawing,
      Consumer<JComponent> requestFocus) {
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
        null);
    initialize(null);
  }

  /// The host controls arrive here, before the first render, so they can be final.
  private MemberForm(
      List<Member> members,
      References references,
      String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      ElementShapes shapes,
      ShapeDrawing drawing,
      Consumer<JComponent> requestFocus,
      ElementControls controls,
      Map<String, SettingValue> siteValues,
      SiteSetup setup) {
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
    this.presentation = presentation;
    this.drawing = drawing;
    this.requestFocus =
        requestFocus == null
            ? JComponent::requestFocusInWindow
            : target -> {
              requestFocus.accept(target);
              return true;
            };
    this.siteValues = siteValues;
    this.setup = setup;
    localShapes = shapes == null;
    this.shapes = localShapes ? new ElementShapes() : shapes;
    for (Member m : members) labels.put(m.name(), presentation.member(m));
    if (localShapes)
      this.shapes.rebuild(
          members, (m, s) -> s ? p(m).singularLabel() : p(m).label(), m -> p(m)::level);
    if (siteValues == null) {
      for (Member member : members)
        member.written().ifPresent(w -> values.put(member.name(), w.value()));
    } else {
      for (var entry : siteValues.entrySet()) {
        if (entry.getValue().source() == ValueSource.WRITTEN)
          entry.getValue().value().ifPresent(value -> values.put(entry.getKey(), value));
      }
    }
    setName("memberForm");
    setOpaque(false);
    body.setOpaque(false);
    add(Ui.column(StudioTheme.px("space-2"), body, guidance.strip()), BorderLayout.NORTH);
  }

  public static MemberForm elementSettings(
      List<Member> members,
      References references,
      String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      ElementShapes shapes,
      ShapeDrawing drawing,
      Consumer<JComponent> requestFocus,
      ElementControls controls,
      MemberForm previous) {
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
            null);
    form.initialize(previous);
    return form;
  }

  /// Install staged values before building the visible tree, then listen for shape changes.
  private void initialize(MemberForm previous) {
    if (previous == null) render();
    else restore(previous);
    unsubscribe = shapes.listen(this::shapeChanged);
  }

  /// A new retained reply can rebind this form when its displayed values already match.
  public boolean displays(List<Member> declarations) {
    if (disposed || declarations.size() != members.size()) return false;
    for (int i = 0; i < declarations.size(); i++) {
      var old = members.get(i);
      var current = declarations.get(i);
      if (!old.sameDeclarationAs(current)
          || !Objects.equals(
              values.get(old.name()), current.written().map(Member.Written::value).orElse(null)))
        return false;
    }
    return true;
  }

  public static MemberForm siteSettings(
      List<Member> members,
      List<String> elements,
      String readOnly,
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
      String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      Map<String, SettingValue> effective,
      List<Member> required,
      SubmitFirstSettings create,
      JButton readOnlyAction,
      MemberForm previous) {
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
            required.isEmpty() ? null : new SiteSetup(required, create));
    form.initialize(previous);
    return form;
  }

  public record ChoiceRepair(String member, String message, Consumer<String> choose) {}

  /// Repairs one exact invalid source value without enabling edits to the retained settings.
  public void choiceRepair(ChoiceRepair repair) {
    if (Objects.equals(choiceRepair, repair)) return;
    choiceRepair = repair;
    render();
  }

  public void onInputChanged(Runnable listener) {
    inputChanged = listener;
  }

  public void onPickReference(BiFunction<Consumer<String>, Runnable, Registration> picker) {
    references =
        new References(references.elements(), references.details(), references.pictures(), picker);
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
        new References(references.elements(), references.details(), source, references.picker());
    render();
  }

  private Runnable uncheckedLevel = () -> {};

  public void onUncheckedLevel(Runnable listener) {
    uncheckedLevel = listener;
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
    if (picker == null ? !shapeRows.containsKey(id) : !canRevealPickerShape(id)) return false;
    return revealAddress(id);
  }

  private boolean canRevealPickerShape(ShapeId id) {
    var shape = geometryAt(id);
    return shape != null && shape.id().equals(id);
  }

  public boolean revealAddress(ShapeId id) {
    var member = member(id);
    if (disposed || member == null) return false;
    if (picker != null) render();
    var target = addressTargets.get(id);
    if (target == null) target = focusTargets.get(id.member());
    // A message can refer to an unset optional setting without writing it.
    if (target == null && member == inlineAdoption) target = addSetting;
    if (target == null && canAddSetting(member) && addSetting != null) {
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
    if (!inheritedFocusTransferred) cancelInheritedSettingFocus();
    releaseInheritedField();
    inputs.close();
    if (submittedInput != null) submittedInput.cancelWith(null);
    inputChanged.run();
    unsubscribe.run();
  }

  /// Keeps save feedback with its setting, even when this form lays its fields out again.
  public void saveProgress(String member, EditSaveProgress progress) {
    String message = progress.message();
    if (submittedInput != null)
      submittedInput.cancelWith(
          progress.awaitingPrint() && !disposed
              ? () -> actions.accept("design.cancel-save")
              : null);
    savingMember = message == null || disposed ? null : member;
    if (saveStatus == null) {
      if (savingMember == null) return;
      saveStatus = Prose.small("", "text-secondary");
      saveStatus.setName("inspectorSavingEdit");
      saveStatus.setFocusable(false);
      cancelSave = Buttons.link("Cancel", Buttons.Height.COMPACT);
      cancelSave.setName("inspectorCancelSave");
      cancelSave.setActionCommand("design.cancel-save");
      cancelSave.putClientProperty("studio.actionId", "design.cancel-save");
      cancelSave.addActionListener(event -> actions.accept("design.cancel-save"));
      saveRow = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
      saveRow.setOpaque(false);
      saveRow.setAlignmentX(Component.LEFT_ALIGNMENT);
      saveRow.add(saveStatus, BorderLayout.CENTER);
      saveRow.add(cancelSave, BorderLayout.LINE_END);
    }
    saveStatus.setText(message);
    saveStatus.getAccessibleContext().setAccessibleName(message);
    cancelSave.setVisible(progress.showCancel() && savingMember != null);
    mountSaveProgress();
  }

  private void mountSaveProgress() {
    var refusal =
        savingMember == null
            ? null
            : changeAddress != null && changeAddress.member().equals(savingMember)
                ? refusalFor(changeAddress)
                : errors.get(new ShapeId(savingMember, -1, null));
    var row = refusal == null ? null : refusal.row;
    var target = row == null ? null : row.getParent();
    var previous = saveRow.getParent();
    if (previous == target
        && (target == null
            || target.getComponentZOrder(saveRow) == target.getComponentZOrder(row) - 1)) return;
    if (previous != null) {
      previous.remove(saveRow);
      previous.revalidate();
      previous.repaint();
    }
    if (target != null) {
      target.add(saveRow, target.getComponentZOrder(row));
      target.revalidate();
      target.repaint();
    }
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

    JComponent adoption(JButton toggle, boolean adopted);

    default JComponent adoptionStatus(boolean adopted) {
      return note(adopted ? "Adoption is in place." : "Adoption is not set for this element.");
    }
  }

  private final CellControls cellControls;
  private final EditAvailability editAvailability;
  private Member inlineAdoption;

  public void refreshDrawingAvailability() {
    drawGates.forEach(Runnable::run);
  }

  public void setSiteBounds(Span bounds) {
    siteBounds = bounds;
    refreshDrawingAvailability();
  }

  private MemberPresentation p(Member member) {
    return labels.get(member.name());
  }

  private MemberValue value(Member m) {
    return isDraft(m) ? draft.initial() : values.get(m.name());
  }

  private boolean isDraft(Member member) {
    return draft != null && draft.member() == member;
  }

  private boolean editable() {
    return readOnly == null;
  }

  private boolean needsSetup() {
    return setup != null && !setup.created;
  }

  private boolean staging() {
    return needsSetup() && setup.open;
  }

  private boolean canEditValues() {
    return editable() && (!needsSetup() || (staging() && !pending));
  }

  private String setUnavailable(Member member) {
    if (!canEditValues()) return readOnly == null ? "This setting cannot be edited now." : readOnly;
    return editAvailability.unavailable(member.name(), false);
  }

  private static boolean scalar(MemberType type) {
    return switch (type) {
      case BOX, POSITIONS, RECORDS, ELEMENTS -> false;
      default -> true;
    };
  }

  private boolean siteSettings() {
    return siteValues != null;
  }

  private Optional<MemberValue> siteDefault(Member member) {
    if (!siteSettings() || isDraft(member) || value(member) != null) return Optional.empty();
    var effective = siteValues.get(member.name());
    return effective == null
        ? p(member).defaultValue()
        : switch (effective.source()) {
          case DEFAULT -> effective.value();
          case WRITTEN -> p(member).defaultValue();
          case UNSET -> Optional.empty();
        };
  }

  private boolean visible(Member m) {
    var written = value(m);
    return written != null
        || (applies(m)
            && (isDraft(m)
                || siteDefault(m).isPresent()
                || (!siteSettings() && inherited(p(m), null).isPresent())));
  }

  private boolean applies(Member member) {
    return unusedWhen(p(member), labels::get, values::get) == null;
  }

  private String unusedWhen(Member member, Member.Field field, Map<String, MemberValue> row) {
    return unusedWhen(p(member).field(field.name()), p(member).fields()::get, row::get);
  }

  private static String unusedWhen(
      MemberPresentation target,
      Function<String, MemberPresentation> siblingPresentation,
      Function<String, MemberValue> siblingValue) {
    var when = target.appliesWhen().orElse(null);
    if (when == null) return null;
    var sibling = siblingPresentation.apply(when.member());
    if (sibling == null) sibling = MemberPresentation.fallback(when.member());
    var effective = siblingValue.apply(when.member());
    if (effective == null) effective = sibling.defaultValue().orElse(null);
    if (when.matches(effective)) return null;
    return effective instanceof MemberValue.TextValue choice
        ? "Not used while " + sibling.label() + " is " + sibling.choiceLabel(choice.text())
        : "Not used while " + sibling.label() + " is unset";
  }

  private boolean canAddSetting(Member m) {
    return value(m) == null
        && !isDraft(m)
        && applies(m)
        && editAvailability.unavailable(m.name(), false) == null;
  }

  private static Optional<String> inherited(MemberPresentation p, MemberValue written) {
    return written == null && p.inheritedValue().isPresent() ? p.inherits() : Optional.empty();
  }

  private String addSettingAction() {
    return siteSettings() ? "inspector.addSiteSetting" : "inspector.addSetting";
  }

  private String removeSettingAction(Member member) {
    if (isDraft(member)) return "inspector.cancelSettingDraft";
    return siteSettings() ? "inspector.removeSiteSetting" : "inspector.removeSetting";
  }

  private void render() {
    render(null, captureInheritedInput());
  }

  private void render(
      SettingPicker.State disclosure, InheritedSettingRequest.Input inheritedInput) {
    if (disposed) return;
    resetRenderedForm();
    var unset =
        staging() ? List.<Member>of() : members.stream().filter(this::canAddSetting).toList();
    inlineAdoption =
        editable() && cellControls != null && unset.size() == 1 && inPlaceOnly(unset.getFirst())
            ? unset.getFirst()
            : null;
    if (disclosure != null && editable() && !unset.isEmpty() && inlineAdoption == null)
      mountPicker(unset, disclosure);
    else renderSettings(unset);
    restoreInheritedInput(inheritedInput);
    if (picker == null && savingMember != null) mountSaveProgress();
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
    var set = staging() ? setup.required : members.stream().filter(this::visible).toList();
    columns = ShapeSummary.measure(this, shapes.shapes());
    addSettingControls(rows, unset, set);
    addMemberGroups(rows, set);
    placeAddSetting(rows, set);
    if (staging()) rows.add(setupActions());
    var page = Ui.column(StudioTheme.px("space-2"), rows.toArray(Component[]::new));
    bindSetupCancel(page);
    body.add(page, BorderLayout.NORTH);
    if (submittedInput != null
        && focusDestination(submittedInput.target) instanceof JTextField field
        && field.isEnabled()
        && field.isEditable()) submittedInput.rebind(field);
  }

  private InheritedSettingRequest.Input captureInheritedInput() {
    if (inheritedRequest == null) return null;
    var address = inheritedRequest.address();
    return inheritedRequest.capture(focusTargets.get(address.member()), textBinding(address));
  }

  private void restoreInheritedInput(InheritedSettingRequest.Input previous) {
    if (inheritedRequest == null) return;
    var address = inheritedRequest.address();
    if (!inheritedRequest.bind(focusTargets.get(address.member()), textBinding(address), previous))
      inheritedRequest = null;
  }

  private void resetRenderedForm() {
    rendering = true;
    if (inheritedRequest != null) inheritedRequest.removing(body);
    releaseInheritedField();
    // A row can receive viewport or focus callbacks while its controls are being removed.
    if (inputs != null) inputs.close();
    inputs = newInputs();
    focusedShape = null;
    body.removeAll();
    shapeRows.clear();
    errors.clear();
    addressTargets.clear();
    shapeRemoves.clear();
    guidance.resetHints();
    focusTargets.clear();
    drawGates.clear();
    addSetting = null;
    picker = null;
  }

  private MemberInputs newInputs() {
    var numbers = new MemberNumberInputs(drawing, () -> siteBounds, staging());
    return new MemberInputs(
        staging(),
        this::setUnavailable,
        actions,
        new MemberInputs.Observer() {
          @Override
          public void edited(Member member, Component component) {
            inputChanged(member, component);
          }

          @Override
          public void refused(ShapeId address, String message) {
            error(address, message);
          }

          @Override
          public void stageValidity(String name, boolean valid) {
            if (valid) setup.invalid.remove(name);
            else setup.invalid.add(name);
            updateSetupActions();
          }
        },
        numbers,
        references);
  }

  private void addSettingControls(List<Component> rows, List<Member> unset, List<Member> set) {
    if (!editable()) {
      rows.add(note(readOnly));
      if (readOnlyAction != null) rows.add(Ui.row(0, readOnlyAction));
    }
    if (staging()) rows.add(note("Fill in the required settings, then save them to settings.ae."));
    if (editable() && !unset.isEmpty()) {
      addSetting =
          Buttons.link(
              siteSettings() ? "Add site setting…" : "Add setting", Buttons.Height.COMPACT);
      addSetting.setName(siteSettings() ? "addSiteSetting" : "addSetting");
      onFormAction(addSetting, addSettingAction());
      if (set.isEmpty() && !siteSettings() && headerAction == null)
        rows.add(line(Ui.label("No settings set.", "text-secondary"), addSetting));
    } else if (set.isEmpty() && !siteSettings())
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
    if (inlineAdoption != null) {
      if (headerAction != null) headerAction.accept(null);
      rows.add(cellControls.adoption(addSetting, false));
      return;
    }
    if (headerAction != null) headerAction.accept(addSetting);
    else if (addSetting != null && siteSettings()) rows.addFirst(line(addSetting));
    else if (addSetting != null && !set.isEmpty()) rows.add(line(addSetting));
    if (cellControls != null)
      members.stream()
          .filter(MemberForm::inPlaceOnly)
          .filter(member -> !visible(member) && setUnavailable(member) != null)
          .findFirst()
          .ifPresent(member -> adoptionStatus(rows, false, setUnavailable(member)));
  }

  private void adoptionStatus(List<Component> rows, boolean adopted, String unavailable) {
    rows.add(cellControls.adoptionStatus(adopted));
    if (readOnly == null && unavailable != null) rows.add(note(unavailable));
  }

  private void bindSetupCancel(JComponent page) {
    if (staging()) {
      var lifetime = inputs;
      bind(
          page,
          "ESCAPE",
          "inspector.cancelRequiredSiteSettings",
          () -> dispatchFormAction(lifetime, "inspector.cancelRequiredSiteSettings"));
    }
  }

  private JComponent setupActions() {
    setup.save = Buttons.primary("Save site settings", Buttons.Height.COMPACT);
    setup.save.setName("saveRequiredSiteSettings");
    onFormAction(setup.save, "inspector.saveRequiredSiteSettings");
    setup.cancel = Buttons.link("Cancel", Buttons.Height.COMPACT);
    setup.cancel.setName("cancelRequiredSiteSettings");
    onFormAction(setup.cancel, "inspector.cancelRequiredSiteSettings");
    setup.refusal = Ui.small("", "danger-text");
    setup.refusal.setName("requiredSiteSettingsRefusal");
    setup.refusal.setVisible(false);
    setup.progress = Ui.small("Saving site settings…", "text-secondary");
    setup.progress.setName("requiredSiteSettingsProgress");
    updateSetupActions();
    return Ui.column(
        StudioTheme.px("space-2"), line(setup.save, setup.cancel), setup.progress, setup.refusal);
  }

  private boolean setupReady() {
    if (!staging() || pending || !setup.invalid.isEmpty()) return false;
    for (var member : setup.required) {
      if (!MemberCollections.complete(value(member))) return false;
    }
    return true;
  }

  private void updateSetupActions() {
    boolean ready = setupReady();
    setup.save.setEnabled(ready);
    setup.progress.setVisible(pending);
    setup.save.setToolTipText(
        pending || ready ? null : "Fill in each required setting and fix any errors.");
    setup.cancel.setEnabled(!pending);
  }

  private void startSetup() {
    setup.open = true;
    render();
    focusAfterLayout(focusTargets.get(setup.required.getFirst().name()));
  }

  private void cancelSetup() {
    setup.open = false;
    setup.invalid.clear();
    for (var member : setup.required) values.remove(member.name());
    rebuildLocalShapes();
    render();
    focusAfterLayout(addSetting);
  }

  private void saveSetup() {
    var submitted = new LinkedHashMap<String, MemberValue>();
    for (var member : setup.required) submitted.put(member.name(), value(member));
    pending = true;
    render();
    int version = inputVersion;
    setup.submit.write(
        submitted,
        () -> !disposed && version == inputVersion,
        result -> {
          pending = false;
          if (disposed) return;
          if (result.applied()) {
            setup.open = false;
            setup.created = true;
          }
          render();
          if (!result.applied()) {
            var reason = result.inlineError();
            if (reason != null) setup.refusal.setText(Html.literal(reason));
            setup.refusal.setVisible(reason != null);
            focusAfterLayout(setup.save);
          } else {
            focusAfterLayout(focusTargets.get(setup.required.getFirst().name()));
          }
        });
  }

  private JComponent group(String title, List<Member> entries) {
    var rows = new ArrayList<Component>();
    var grid = new FormLine.Grid();
    if (title != null) rows.add(groupTitle(title));
    for (var m : entries) rows.add(memberRow(m, grid));
    var column = Ui.column(StudioTheme.px("space-2"), rows.toArray(Component[]::new));
    var formRows = new ArrayList<FormRow>();
    collectFormRows(column, formRows);
    FormRow.alignLabels(formRows);
    return column;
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
    var label = Ui.title(Html.literal(title));
    label.setBorder(Ui.pad(StudioTheme.px("space-4"), 0, 0, 0));
    return label;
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

  private JComponent memberRow(Member m, FormLine.Grid grid) {
    var p = p(m);
    var defaultValue = siteDefault(m);
    var value = value(m);
    var inactive = unusedWhen(p, labels::get, values::get);
    var memberAddress = new ShapeId(m.name(), -1, null);
    if (staging() && value == null && !scalar(m.type())) return requiredCollection(m, p);
    if (inactive != null && value != null && !scalar(m.type())) {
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
    } else {
      scalarRows(rows, m, p, value, defaultValue, inactive);
    }
    FormGuidance.description(p, m.name()).ifPresent(rows::add);
    if (!errors.containsKey(memberAddress)) rows.add(refusalRow(memberAddress, false));
    return Ui.column(0, rows.toArray(Component[]::new));
  }

  private void referenceRows(
      List<Component> rows, Member m, MemberPresentation p, MemberValue value) {
    var refs =
        (MemberValue.ElementsValue) (value == null ? p.inheritedValue().orElseThrow() : value);
    var address = new ShapeId(m.name(), -1, null);
    var title = Ui.small(Html.literal(p.label()), "text-secondary");
    var field = MemberInputs.Field.scalar(m, p, refs, Optional.empty(), true);
    var reference = inputs.referenceList(field, edit -> submitEdit(m, edit, true));
    trackReference(field, reference);
    if (p.inherits().isPresent())
      rows.add(line(title, valueSource(reference, p, m.type(), value, address)));
    else rows.add(line(title));
    focusTargets.put(m.name(), reference.focusTarget());
    addressTargets.put(address, reference.focusTarget());
    rows.add(reference);
  }

  private JComponent requiredCollection(Member m, MemberPresentation p) {
    var add =
        Buttons.secondary("Set " + p.label().toLowerCase(Locale.ROOT), Buttons.Height.COMPACT);
    add.setName("set-required-" + m.name());
    onRowAction(add, new ShapeId(m.name(), -1, null), "inspector.addRow");
    focusTargets.put(m.name(), add);
    var label = line(add, Ui.small("Required", "text-secondary"));
    return FormGuidance.description(p, m.name())
        .map(description -> Ui.column(0, label, description))
        .orElse(label);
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
    rows.add(refusalRow(memberAddress, false));
    FormGuidance.description(p, m.name()).ifPresent(rows::add);
    return Ui.column(0, rows.toArray(Component[]::new));
  }

  private void recordRows(
      List<Component> rows, Member m, MemberPresentation p, MemberValue.RecordsValue records) {
    rows.add(listHeading(m));
    for (int index = 0; index < records.rows().size(); index++) {
      recordRow(rows, m, p, records.rows().get(index), index);
    }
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
      if (unusedWhen(m, field, record) != null) continue;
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
    var inactiveField = unusedWhen(m, field, record);
    if (inactiveField != null && !record.containsKey(field.name())) return;
    if (!canEditValues()
        && !record.containsKey(field.name())
        && inherited(p.field(field.name()), null).isEmpty()) return;
    if (field.type() == MemberType.BOX || field.type() == MemberType.POSITIONS) {
      recordGeometryField(rows, m, p, record, index, field, inactiveField);
    } else if (!hasShape) {
      fieldRows(rows::add, m, index, field, record.get(field.name()), inactiveField, true);
    } else {
      FormGuidance.addFieldDescription(
          rows::add, p.field(field.name()), new ShapeId(m.name(), index, field.name()));
    }
  }

  private void recordGeometryField(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      Map<String, MemberValue> record,
      int index,
      Member.Field field,
      String inactiveField) {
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
      track(add, m, index, id, fp.help());
      onRowAction(add, id, "inspector.addShape");
      if (drawing != null) drawGates.add(() -> gate(add, drawing.pickReason(id), add.getText()));
      rows.add(indented(line(add)));
    }
  }

  private void scalarRows(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      MemberValue value,
      Optional<MemberValue> defaultValue,
      String inactive) {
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
    var fallback = defaultValue.or(() -> inherited(p, value).flatMap(key -> p.inheritedValue()));
    if (value == null && fallback.isPresent() && !(editor instanceof NumberField))
      showPlaceholder(editor, p, m.type(), fallback.get(), inherited(p, value).isPresent());
    parts.add(editor);
    focusTargets.put(m.name(), target);
    addressTargets.put(address, target);
    track(target, m, -1, null, besideDescription(p));
    if (!(editor instanceof NumberField))
      p.unit().ifPresent(u -> parts.add(Ui.small(Html.literal(u), "text-secondary")));
    if (defaultValue.isPresent()) parts.add(Ui.small("Default", "text-muted"));
    if (staging()) parts.add(Ui.small("Required", "text-secondary"));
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

  private JButton scalarReset(Member member, MemberValue value) {
    return canEditValues()
            && (isDraft(member)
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

  private String blockText(Member member) {
    var current = value(member);
    return current == null ? "" : current.toJson().toString();
  }

  private JComponent scalarEditor(MemberInputs.Field field, ChoiceRepair repair) {
    if (repair != null) return inputs.repairChoice(field, repair);
    var member = field.member();
    var editor =
        inputs.create(
            field,
            () -> value(member),
            edit ->
                submitEdit(
                    member,
                    edit,
                    !staging()
                        && (isDraft(member)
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
      MemberValue value,
      List<Component> parts,
      JComponent editor,
      JButton reset,
      ChoiceRepair repair,
      ShapeId address) {
    if (cellBlock(m) && editor instanceof JTextField field && parts.size() == 2 && repair == null) {
      rows.add(cellControls.block(field, () -> blockText(m)));
      rows.add(refusalRow(address, false));
      return true;
    }
    if (cellControls != null
        && inPlaceOnly(m)
        && repair == null
        && value instanceof MemberValue.TextValue text
        && text.text().equals("in_place")) {
      if (reset == null) adoptionStatus(rows, true, editAvailability.unavailable(m.name(), true));
      else {
        focusTargets.put(m.name(), reset);
        addressTargets.put(address, reset);
        rows.add(cellControls.adoption(reset, true));
      }
      rows.add(refusalRow(address, false));
      return true;
    }
    return false;
  }

  private void pictureRows(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      String inactive,
      ChoiceRepair repair,
      ShapeId address,
      JComponent target,
      JButton reset,
      PicturePicker picker) {
    // Tiles need the Inspector's full width, so the label sits above them as for a list.
    var heading = Ui.small(Html.literal(p.label()), "text-secondary");
    heading.setLabelFor(target);
    track(heading, m, -1, null, besideDescription(p));
    rows.add(reset != null ? line(heading, reset) : line(heading));
    if (reset != null) picker.onClear(() -> reset.doClick(0));
    rows.add(picker);
    rows.add(refusalRow(address, false));
    if (inactive != null) rows.add(note(inactive));
    if (repair != null) errors.get(address).show(repair.message());
  }

  private void ordinaryScalarRows(
      List<Component> rows,
      MemberInputs.Field field,
      String inactive,
      List<Component> parts,
      JComponent editor,
      JButton reset,
      ChoiceRepair repair) {
    var m = field.member();
    var p = field.presentation();
    var address = field.address();
    var scalar = memberRow(p, editor, address);
    if (parts.size() > 2)
      scalar.setMeta(
          Ui.row(
              StudioTheme.px("space-4"), parts.subList(2, parts.size()).toArray(Component[]::new)));
    if (reset != null) {
      scalar.setFocusable(true);
      track(scalar, m, -1, null, besideDescription(p));
      bind(scalar, "DELETE", removeSettingAction(m), () -> reset.doClick(0));
    }
    track(scalar.label(), m, -1, null, besideDescription(p));
    rows.add(scalar);
    rows.add(refusalRow(address, false));
    addLevelNote(rows::add, editor, field, false);
    if (inactive != null) rows.add(note(inactive));
    if (repair != null) errors.get(address).show(repair.message());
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
                    refs.names().get(i), display.rowName(i), references.elements()::contains)));
    }
    rows.add(
        ProblemDetails.disclosure(
            "inactive-" + member.name() + "-details", Json.encode(value.toJson())));
  }

  private static void showPlaceholder(
      JComponent editor,
      MemberPresentation p,
      MemberType type,
      MemberValue fallback,
      boolean inherited) {
    String text = p.display(type, fallback);
    if (editor instanceof JTextField field) {
      field.putClientProperty("JTextField.placeholderText", text);
      if (inherited) field.getAccessibleContext().setAccessibleDescription("Site value " + text);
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
      MemberValue value,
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
            });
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
      MemberValue value,
      String inactive,
      boolean showDescriptionHere) {
    var fp = p(m).field(field.name());
    var binding = MemberInputs.Field.record(m, index, field, fp, value, inactive == null);
    var address = binding.address();
    var title = Ui.small(Html.literal(fp.label()), "text-secondary");
    var control =
        inputs.create(binding, () -> valueAt(m, address), edit -> saveRecordField(m, edit));
    trackReference(binding, control);
    var target = MemberInputs.focusTarget(control);
    addressTargets.put(address, target);
    target.putClientProperty("address", address);
    String hint = besideDescription(fp);
    track(target, m, index, shapeOf(m, index), hint);
    var inheritance = inherited(fp, value);
    if (inheritance.isPresent() && !(control instanceof NumberField))
      showPlaceholder(control, fp, field.type(), fp.inheritedValue().orElseThrow(), true);
    title.setLabelFor(control);
    title.putClientProperty("address", address);
    track(title, m, index, shapeOf(m, index), hint);
    var parts = new ArrayList<Component>(List.of(title, control));
    if (!(control instanceof NumberField))
      fp.unit().ifPresent(u -> parts.add(Ui.small(Html.literal(u), "text-secondary")));
    if (fp.inherits().isPresent())
      parts.add(valueSource(control, fp, field.type(), value, address));
    else if (canEditValues() && value != null && !field.required())
      parts.add(removeField(address, fp));
    var line = memberRow(fp, control, address);
    if (parts.size() > 2)
      line.setMeta(
          Ui.row(
              StudioTheme.px("space-4"), parts.subList(2, parts.size()).toArray(Component[]::new)));
    line.label().putClientProperty("address", address);
    track(line.label(), m, index, shapeOf(m, index), hint);
    // A record's fields sit in the record's own column, like its box, so labels share one edge.
    var row = inactive == null ? line : Ui.column(0, line, note(inactive));
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    add.accept(row);
    add.accept(refusalRow(address, false));
    addLevelNote(add, control, binding, false);
    if (showDescriptionHere) FormGuidance.addFieldDescription(add, fp, address);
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
        shapeOf(field.member(), row),
        besideDescription(field.presentation()));
    inputs.references.trackTarget(reference, reference);
  }

  /// A refusal sits directly under the row of the field it refuses, so it never reads as the next
  /// row's.
  private JComponent refusalRow(ShapeId address, boolean indent) {
    var text = Prose.small("", "danger-text");
    text.setName(
        "refusal-"
            + (address.row() < 0 && address.field() == null ? address.member() : suffix(address)));
    text.setFocusable(false);
    var icon = new JLabel(Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
    icon.setVerticalAlignment(SwingConstants.TOP);
    var row = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    row.setOpaque(false);
    row.add(icon, BorderLayout.LINE_START);
    row.add(text, BorderLayout.CENTER);
    if (indent) row.setBorder(Ui.pad(0, StudioTheme.px("space-24"), 0, 0));
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    var refusal = new Refusal(row, text);
    refusal.show(null);
    errors.put(address, refusal);
    return row;
  }

  private JButton removeField(ShapeId address, MemberPresentation presentation) {
    var reset = Buttons.link(settingVerb(presentation, false), Buttons.Height.COMPACT);
    reset.setName("remove-" + suffix(address));
    var lifetime = inputs;
    reset.addActionListener(e -> {
      if (lifetime.isOpen()) runAddressAction(address, "inspector.removeField");
    });
    bind(reset, "DELETE", "inspector.removeField", () -> reset.doClick(0));
    return reset;
  }

  private FormRow memberRow(MemberPresentation presentation, JComponent control, ShapeId address) {
    FormGuidance.describeControl(control, presentation);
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
    var records = (MemberValue.RecordsValue) value(m);
    boolean structural =
        shapeOf(m, address.row()) != null
            || m.fields().stream().anyMatch(f -> p(m).field(f.name()).appliesWhen().isPresent())
            || p(m).field(address.field()).inherits().isPresent()
            || next instanceof MemberValue.BoxValue
            || next instanceof MemberValue.PositionsValue;
    submitEdit(
        m,
        edit.withValue(MemberCollections.setField(records, address.row(), address.field(), next)),
        structural);
  }

  private JPanel recordHeader(Member m, int index) {
    var name = Ui.small(Html.literal(p(m).rowName(index)), "text-primary");
    track(name, m, index, null, besideDescription(p(m)));
    return canEditValues() ? line(name, remove(m, index)) : line(name);
  }

  private JPanel listHeading(Member m) {
    var parts = new ArrayList<Component>();
    var title = Ui.small(Html.literal(p(m).label()), "text-secondary");
    track(title, m, -1, null, besideDescription(p(m)));
    parts.add(title);
    if (canEditValues()) {
      parts.add(listAdd(m));
      if (!m.required() && rowCount(m) == 0) parts.add(remove(m, -1));
    }
    return line(parts.toArray(Component[]::new));
  }

  private JButton listAdd(Member m) {
    boolean draw = draws(m) && drawing != null;
    String label = listAddLabel(m);
    var button = Buttons.link(Html.literal(label), Buttons.Height.COMPACT);
    button.getAccessibleContext().setAccessibleName(label);
    button.setToolTipText(label);
    button.setName("add-" + m.name());
    onRowAction(
        button, new ShapeId(m.name(), -1, null), draw ? "inspector.addShape" : "inspector.addRow");
    if (draw) drawGates.add(() -> gate(button, drawing.addReason(m.name()), label));
    focusTargets.putIfAbsent(m.name(), button);
    track(button, m, -1, null, besideDescription(p(m)));
    return button;
  }

  private static boolean draws(Member m) {
    return spatialType(m.type()) || m.fields().stream().anyMatch(f -> spatialType(f.type()));
  }

  private static boolean spatialType(MemberType type) {
    return type == MemberType.BOX || type == MemberType.POSITIONS;
  }

  private JButton remove(Member m, int index) {
    String id = index < 0 ? removeSettingAction(m) : "inspector.removeRow";
    String title = index < 0 ? resetLabel(m) : rowRemoveLabel(m);
    var button =
        index < 0
            ? Buttons.link(title, Buttons.Height.COMPACT)
            : Buttons.quiet(
                Icons.get("close", StudioTheme.px("icon-sm"), "accent-text"),
                title,
                Buttons.Height.COMPACT);
    button.getAccessibleContext().setAccessibleName(title);
    if (index < 0 && !isDraft(m)) {
      String result = removalResult(m);
      button.setToolTipText(result);
      button.getAccessibleContext().setAccessibleDescription(result);
    }
    button.setFocusable(true);
    button.setName("remove-" + m.name() + "-" + index);
    var shape = shapeOf(m, index);
    onRowAction(button, shape == null ? new ShapeId(m.name(), index, null) : shape, id);
    track(button, m, index, shape, besideDescription(p(m)));
    bind(button, "DELETE", id, () -> button.doClick(0));
    return button;
  }

  private String resetLabel(Member member) {
    if (isDraft(member)) return "Cancel";
    var effective = siteSettings() ? siteValues.get(member.name()) : null;
    return settingVerb(p(member), effective != null && effective.source() == ValueSource.DEFAULT);
  }

  /// What removing a written setting returns to, in the engine's own values and the member's label.
  /// A member with neither a site value nor a default it declares says what the act does and then
  /// the member's own description from the engine, which says what an unwritten value means; Studio
  /// never words a result itself.
  private String removalResult(Member member) {
    var p = p(member);
    if (p.inherits().isPresent())
      return p.inheritedValue()
          .map(site ->
              "Removes this value. "
                  + p.label()
                  + " then uses the site value, "
                  + p.display(member.type(), site)
                  + ".")
          .orElse("Removes this value. " + p.label() + " then uses the site value.");
    var effective = siteSettings() ? siteValues.get(member.name()) : null;
    var fallback =
        p.defaultValue()
            .or(() ->
                effective != null && effective.source() == ValueSource.DEFAULT
                    ? effective.value()
                    : Optional.empty());
    if (fallback.isPresent())
      return "Removes this value. "
          + p.label()
          + " then uses the default, "
          + p.display(member.type(), fallback.get())
          + ".";
    return p.description()
        .map(String::strip)
        .filter(description -> !description.isEmpty())
        .map(description ->
            "Removes this value. " + description + (description.matches(".*[.!?]$") ? "" : "."))
        .orElse("Removes this value.");
  }

  private String rowRemoveLabel(Member member) {
    return "Remove " + p(member).singularLabel().toLowerCase(Locale.ROOT);
  }

  private static String settingVerb(MemberPresentation p, boolean observedDefault) {
    if (p.inherits().isPresent()) return "Use site value";
    if (observedDefault || p.defaultValue().isPresent()) return "Use default";
    return "Remove";
  }

  private ShapeId shapeOf(Member m, int row) {
    return shapes.shapes().stream()
        .map(ElementShapes.Shape::id)
        .filter(id -> id.member().equals(m.name()) && id.row() == row)
        .findFirst()
        .orElse(null);
  }

  private JComponent shapeRow(Member m, ShapeId id, String fallbackName, MemberValue geometry) {
    var shape = shapes.shapes().stream().filter(s -> s.id().equals(id)).findFirst();
    String name = shape.map(ElementShapes.Shape::name).orElse(fallbackName);
    int role = shape.map(ElementShapes.Shape::role).orElse(1);
    boolean footprint =
        geometry instanceof MemberValue.BoxValue ? boxFootprint(m, id) : horizontalPath(m);

    var summary = ShapeNumbers.parts(geometry, footprint);
    var record = record(m, id.row());
    var level = rowLevel(m, id);
    JComponent height = null;
    if (level != null && !levelDisplayedInRow(m, id, level)) {
      height = Ui.small(Html.literal(levelText(level)), "text-secondary");
      height.setName("shape-level-" + suffix(level.address()));
    }
    JButton remove =
        canEditValues() && (id.row() >= 0 || !m.required()) ? remove(m, id.row()) : null;
    var top = columns.line(name, role, summary, height);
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
    var row =
        new StudioPanel() {
          @Override
          public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
          }

          @Override
          protected void paintBorder(Graphics g) {
            super.paintBorder(g);
            boolean focused = id.equals(focusedShape);
            if (!focused && !shapes.hovered().filter(id::equals).isPresent()) return;
            g.setColor(StudioTheme.color(focused ? "focus-ring" : "border-strong"));
            int w = StudioTheme.px(focused ? "stroke-focus" : "stroke-hairline");
            for (int i = 0; i < w; i++)
              g.drawRect(i, i, getWidth() - 2 * i - 1, getHeight() - 2 * i - 1);
          }
        };
    row.setFocusable(true);
    row.getAccessibleContext().setAccessibleName(name);
    row.setLayout(new BoxLayout(row, BoxLayout.Y_AXIS));
    // The ring is drawn inside the row, so its last line (often a refusal) keeps clear of it. The
    // row shows as a card when current or hovered, so its labels and range hints keep the
    // compact row inset from its edges.
    int inset = StudioTheme.px("space-6");
    row.setBorder(
        Ui.pad(0, inset, StudioTheme.px("stroke-focus") + StudioTheme.px("space-2"), inset));
    header.setAlignmentX(Component.LEFT_ALIGNMENT);
    row.add(header);
    if (remove != null) {
      shapeRemoves.put(id, remove);
      bind(
          row,
          "DELETE",
          id.row() >= 0 ? "inspector.removeRow" : removeSettingAction(m),
          () -> remove.doClick(0));
    }
    row.setName("shape-" + id.member() + "-" + id.row() + "-" + id.field());
    focusTargets.putIfAbsent(m.name(), row);
    var editor = shapeEditor(m, id, name, geometry, footprint, inputs);
    var presentation = p(m);
    FormGuidance.describeShape(row, editor, presentation);
    editor.setAlignmentX(Component.LEFT_ALIGNMENT);
    inputs.trackEdits(editor, m);
    row.add(editor);
    row.add(refusalRow(id, true));
    trackTree(row, m, id.row(), id, besideDescription(presentation));
    addShapeRecordFields(row, m, id, record);
    shapeRows.put(id, row);
    addressTargets.put(id, row);
    return row;
  }

  private void addShapeRecordFields(
      JPanel row, Member member, ShapeId shape, Map<String, MemberValue> record) {
    if (shape.row() < 0) return;
    // The record appends field descriptions once, even if its controls appear on several shapes.
    for (var field : member.fields()) {
      var inactive = unusedWhen(member, field, record);
      if (inactive != null && !record.containsKey(field.name())) continue;
      if (field.type() == MemberType.BOX
          || field.type() == MemberType.POSITIONS
          || (!canEditValues()
              && !record.containsKey(field.name())
              && inherited(p(member).field(field.name()), null).isEmpty())) continue;
      fieldRows(row::add, member, shape.row(), field, record.get(field.name()), inactive, false);
    }
  }

  private JComponent shapeEditor(
      Member member,
      ShapeId id,
      String name,
      MemberValue geometry,
      boolean footprint,
      MemberInputs lifetime) {
    return switch (geometry) {
      case MemberValue.BoxValue box -> boxEditor(member, id, name, box, footprint, lifetime);
      case MemberValue.PositionsValue positions ->
          positionsEditor(member, id, name, positions.points(), footprint, lifetime);
      default -> throw new IllegalArgumentException("Not a shape");
    };
  }

  private BoxField boxEditor(
      Member member,
      ShapeId id,
      String name,
      MemberValue.BoxValue box,
      boolean footprint,
      MemberInputs lifetime) {
    var lo = box.span().min();
    var hi = box.span().max();
    var editor =
        new BoxField(
            name,
            new BoxField.Point(lo.x(), lo.y(), lo.z()),
            new BoxField.Point(hi.x(), hi.y(), hi.z()));
    configureCoordinates(editor.minimum(), name + " Min", footprint, setUnavailable(member));
    configureCoordinates(editor.maximum(), name + " Max", footprint, setUnavailable(member));
    editor.onCommit((min, max) -> {
      var low = new Point(min.x(), min.y(), min.z());
      var high = new Point(max.x(), max.y(), max.z());
      var changed = !low.equals(lo) ? editor.minimum() : editor.maximum();
      var old = !low.equals(lo) ? lo : hi;
      var next = !low.equals(lo) ? low : high;
      int axis = old.x() != next.x() ? 0 : old.y() != next.y() ? 1 : 2;
      submitShape(
          member,
          id,
          lifetime,
          changed.axis(axis).input(),
          new MemberValue.BoxValue(new Span(low, high)));
    });
    return editor;
  }

  private JComponent positionsEditor(
      Member member,
      ShapeId id,
      String name,
      List<Point> points,
      boolean horizontal,
      MemberInputs lifetime) {
    var rows = new ArrayList<Component>();
    for (int i = 0; i < points.size(); i++) {
      int index = i;
      var point = points.get(i);
      String label = "Point " + (i + 1);
      String title = name + " " + label;
      var editor = new CoordinateField(title, point.x(), point.y(), point.z());
      var pointAddress = horizontal ? new ShapeId(member.name(), index, null) : null;
      configureCoordinates(editor, title, horizontal, setUnavailable(member));
      editor.onCommit((axis, value) -> {
        // A horizontal edit replaces one coordinate in the full authored point.
        if (horizontal && axis == 1) return;
        submitShape(
            member,
            id,
            lifetime,
            editor.axis(axis).input(),
            MemberCollections.setCoordinate(points, index, axis, value));
      });
      var field = horizontal ? horizontalPoint(editor, pointAddress, title, point.y()) : editor;
      var line = new FormRow(label, field);
      if (canEditValues() && id.row() < 0) line.setMeta(removePoint(id, index, pointAddress));
      rows.add(line);
    }
    return Ui.column(StudioTheme.px("space-4"), rows.toArray(Component[]::new));
  }

  private JComponent horizontalPoint(
      CoordinateField editor, ShapeId address, String title, long y) {
    var x = editor.axis(0).input();
    x.putClientProperty("address", address);
    editor.axis(2).input().putClientProperty("address", address);
    addressTargets.put(address, x);
    var sourceY = Prose.small("Y " + y + " in file", "text-secondary");
    sourceY.setName("source-y-" + address.member() + "-" + address.row());
    sourceY.setFocusable(false);
    sourceY.getAccessibleContext().setAccessibleName(title + " Y in file, " + y);
    String reason = "Only X and Z shape the path. Y stays as written.";
    sourceY.getAccessibleContext().setAccessibleDescription(reason);
    sourceY.setToolTipText(reason);
    return Ui.column(StudioTheme.px("space-2"), editor, sourceY);
  }

  private JButton removePoint(ShapeId path, int index, ShapeId pointAddress) {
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

  private void configureCoordinates(
      CoordinateField coordinates, String title, boolean hideY, String disabled) {
    for (int axis = 0; axis < 3; axis++) {
      int index = axis;
      NumberField number = coordinates.axis(axis);
      var input = number.input();
      input.putClientProperty("studio.numberField", number);
      input.setName(title + " " + "XYZ".charAt(axis));
      String written = input.getText();
      ValueControl.designUndo(input, () -> written, actions);
      if (hideY && axis == 1) coordinates.setAxisVisible(axis, false);
      if (disabled != null) number.setDisabledReason(disabled);
      Runnable bounds =
          () -> {
            if (siteBounds == null) {
              number.clearRange();
              return;
            }
            var lo = siteBounds.min();
            var hi = siteBounds.max();
            number.setRange(
                index == 0 ? lo.x() : index == 1 ? lo.y() : lo.z(),
                index == 0 ? hi.x() : index == 1 ? hi.y() : hi.z());
          };
      drawGates.add(bounds);
    }
  }

  private void submitShape(
      Member member, ShapeId id, MemberInputs lifetime, JTextField field, MemberValue next) {
    if (!lifetime.isOpen()) return;
    var edit = new MemberInputs.Edit(id, field, null, next, false);
    if (id.row() < 0) submitEdit(member, edit, true);
    else saveRecordField(member, edit);
  }

  private record RowLevel(
      ShapeId address, MemberType type, MemberPresentation presentation, MemberValue value) {
    LevelId id() {
      return new LevelId(address.member(), address.row(), address.field());
    }
  }

  private Map<String, MemberValue> record(Member member, int row) {
    return recordAt(value(member), row);
  }

  private static Map<String, MemberValue> recordAt(MemberValue value, int row) {
    if (row >= 0
        && value instanceof MemberValue.RecordsValue records
        && row < records.rows().size()) return records.rows().get(row);
    return Map.of();
  }

  private boolean levelDisplayedInRow(Member member, ShapeId shape, RowLevel level) {
    if (shape.row() < 0) return false;
    if (level.address().member().equals(shape.member()) && level.address().row() == shape.row())
      return true;
    var values = record(member, shape.row());
    for (var field : member.fields()) {
      if (!values.containsKey(field.name())) continue;
      var presentation = p(member).field(field.name());
      if (presentation.label().equals(level.presentation().label())
          && Objects.equals(values.get(field.name()), level.value())) return true;
    }
    return false;
  }

  private RowLevel rowLevel(Member member, ShapeId shape) {
    if (shape.row() >= 0) {
      for (var field : member.fields()) {
        var level = levelAt(member, new ShapeId(member.name(), shape.row(), field.name()));
        if (level != null) return level;
      }
    }
    for (var candidate : members) {
      var level = levelAt(candidate, new ShapeId(candidate.name(), -1, null));
      if (level != null) return level;
    }
    return null;
  }

  private RowLevel levelAt(ShapeId id) {
    var member = member(id);
    return member == null ? null : levelAt(member, id);
  }

  private RowLevel levelAt(Member member, ShapeId id) {
    if (!applies(member)) return null;
    if (id.field() == null && id.row() < 0)
      return level(id, member.type(), p(member), value(member));
    var field = declaredField(member, id.field());
    if (field == null || id.row() >= rowCount(member)) return null;
    var row = record(member, id.row());
    if (unusedWhen(member, field, row) != null) return null;
    return level(id, field.type(), p(member).field(field.name()), row.get(field.name()));
  }

  private static RowLevel level(
      ShapeId id, MemberType type, MemberPresentation p, MemberValue value) {
    if (p.coordinate().filter("y"::equals).isEmpty()) return null;
    var effective =
        Optional.ofNullable(value).or(p::inheritedValue).or(p::defaultValue).orElse(null);
    return new RowLevel(id, type, p, effective);
  }

  /// A level with no value says so, so a summary never ends on a bare label ("Bowl floor not set").
  private static String levelText(RowLevel level) {
    var p = level.presentation();
    if (level.value() == null) return p.label() + " not set";
    return p.label() + " " + p.display(level.type(), level.value());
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

  private boolean boxFootprint(Member m, ShapeId id) {
    return (id.field() == null ? p(m) : p(m).field(id.field())).footprint();
  }

  private boolean horizontalPath(Member member) {
    return !siteSettings() && member.type() == MemberType.POSITIONS && p(member).footprint();
  }

  private boolean pathPoint(Member member, ShapeId address) {
    return address != null
        && address.row() >= 0
        && address.field() == null
        && address.member().equals(member.name())
        && horizontalPath(member);
  }

  private static void gate(JButton button, String reason, String label) {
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

  private ShapeId componentAddress(Component component, Member member, int row, ShapeId shape) {
    if (component instanceof JComponent c) {
      if (c.getClientProperty("address") instanceof ShapeId id) return id;
      if (c.getClientProperty("level") instanceof LevelId id)
        return new ShapeId(id.member(), id.row(), id.field());
    }
    return shape == null ? new ShapeId(member.name(), row, null) : shape;
  }

  private void target(ActionTarget selection) {
    touch();
    inputs.references.clearTarget();
    activeTarget = selection;
  }

  private void trackTree(Component c, Member m, int index, ShapeId id, String hint) {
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

  private void track(Component c, Member m, int index, ShapeId id, String hint) {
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
              var row = shapeRows.get(id);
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
      target(null);
      return;
    }
    var geometry = geometryAt(current);
    var row = geometry == null ? addressTargets.get(current) : shapeRows.get(geometry.id());
    if (row != null) {
      showShapeTab.run();
      revealAfterLayout(row, false);
    }
  }

  private Member member(ShapeId address) {
    if (address == null) return null;
    return members.stream().filter(m -> m.name().equals(address.member())).findFirst().orElse(null);
  }

  private MemberValue valueAt(Member member, ShapeId address) {
    return address.field() == null
        ? value(member)
        : record(member, address.row()).get(address.field());
  }

  private ElementShapes.Shape geometryAt(ShapeId address) {
    var m = member(address);
    return m == null ? null : geometryAt(m, address, levelAt(m, address) != null);
  }

  private ElementShapes.Shape geometryAt(Member m, ShapeId address, boolean recordLevel) {
    if (!applies(m)) return null;
    for (var shape : shapes.shapes()) {
      var id = shape.id();
      if (!matchesShapeAddress(shape, address, recordLevel)) continue;
      if (id.field() != null) {
        var field =
            m.fields().stream().filter(f -> f.name().equals(id.field())).findFirst().orElse(null);
        if (field == null || unusedWhen(m, field, record(m, id.row())) != null) continue;
      }
      var geometry = valueAt(m, id);
      if (geometry instanceof MemberValue.BoxValue
          || geometry instanceof MemberValue.PositionsValue) return shape;
    }
    return null;
  }

  private static boolean matchesShapeAddress(
      ElementShapes.Shape shape, ShapeId address, boolean recordLevel) {
    var id = shape.id();
    // A grip on one vertex addresses that point; its strip is the point list's.
    boolean vertex =
        shape.kind() == ElementShapes.ShapeKind.POINTS
            && id.row() < 0
            && address.row() >= 0
            && address.field() == null
            && id.member().equals(address.member());
    return id.equals(address)
        || vertex
        || (id.row() == address.row()
            && id.member().equals(address.member())
            && (address.field() == null || recordLevel));
  }

  private boolean selectAddress(ShapeId id) {
    return selectAddress(id, id);
  }

  private boolean selectAddress(ShapeId address, ShapeId previewAddress) {
    var selection = targetAt(address);
    if (selection == null) return false;
    selectTarget(selection, previewAddress);
    return true;
  }

  private void selectTarget(ActionTarget selection, ShapeId previewAddress) {
    target(selection);
    var member = selection.member();
    boolean level = levelAt(member, previewAddress) != null;
    select(previewAddress, level || geometryAt(member, previewAddress, false) != null);
  }

  private ActionTarget targetAt(ShapeId address) {
    var member = member(address);
    if (member == null) return null;
    var target = new ActionTarget(member, address);
    return target.existsIn(value(member)) ? target : null;
  }

  private static Member.Field declaredField(Member member, String name) {
    for (var field : member.fields()) if (field.name().equals(name)) return field;
    return null;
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
    var target = targetAt(address);
    if (target == null) return false;
    if (picker != null) render();
    selectTarget(target, address);
    if ("inspector.editWithKeys".equals(action)) {
      // This address selects the grip's shape. The workspace command owns the focus transfer.
      if (!acceptsCommands()
          || !canSet(target.member())
          || gripFocusReason == null
          || gripFocusReason.get() != null) return false;
    } else if (!canRunAction(action)) return false;
    actions.accept(action);
    return true;
  }

  private void highlight() {
    var geometry = geometryAt(shapes.current().orElse(null));
    var selected = geometry == null ? null : geometry.id();
    var hover = shapes.hovered().orElse(null);
    shapeRows.forEach((id, row) -> {
      boolean current = id.equals(selected);
      boolean hovered = id.equals(hover);
      StudioTheme.bg(row, current ? "surface-selected" : "surface-hover");
      var remove = shapeRemoves.get(id);
      if (remove != null) remove.setVisible(current || hovered || id.equals(focusedShape));
      row.setOpaque(current || hovered);
      row.repaint();
    });
  }

  private void inputChanged(Member member, Component field) {
    if (rendering && submittedInput != null && field == submittedInput.field) return;
    if (!rendering) cancelInheritedSettingFocus();
    if (field == null || submittedInput == null || field != submittedInput.field)
      inputChanges.put(member.name(), ++inputVersion);
    inputChanged.run();
  }

  private void error(ShapeId address, String message) {
    var error = refusalFor(address);
    if (error != null)
      error.show(
          message, addressTargets.get(address) instanceof JTextField field ? field : null, false);
  }

  /// The refusal row under the address's own field, or the setting's own when that field is not
  /// shown.
  private Refusal refusalFor(ShapeId address) {
    var exact = errors.get(address);
    return exact != null ? exact : errors.get(new ShapeId(address.member(), -1, null));
  }

  private void clearError(ShapeId address) {
    error(address, null);
    error(new ShapeId(address.member(), -1, null), null);
  }

  private void change(Member m, MemberValue next, boolean structural) {
    submitEdit(m, MemberInputs.Edit.setting(m, next), structural);
  }

  private boolean canSubmit(Member member, MemberValue next) {
    return !disposed
        && !rendering
        && canEditValues()
        && editAvailability.unavailable(member.name(), next == null) == null
        && !pending;
  }

  private void submitEdit(Member m, MemberInputs.Edit edit, boolean structural) {
    var next = edit.value();
    if (!canSubmit(m, next)) {
      var number = numberOf(edit.text());
      if (number != null) number.submissionDeclined();
      return;
    }
    var address = edit.address();
    if (staging()) {
      if (edit.text() != null || edit.kit() != null)
        setup.invalid.remove(MemberInputs.fieldName(address));
      stageChange(m, next, structural, address);
      return;
    }
    if (unchanged(m, next)) {
      if (edit.text() != null) ValueControl.accept(edit.text(), edit.text().getText());
      clearError(address);
      return;
    }
    pending = true;
    changeAddress = address;
    var input =
        edit.text() == null ? null : new SubmittedInput(focusTarget(edit.text()), edit.text());
    var number = input == null ? null : input.number();
    if (number != null) number.setPending(true);
    MemberInputs.pending(edit.kit(), true);
    submittedInput = input;
    int version = inputChanges.getOrDefault(m.name(), 0);
    BooleanSupplier current =
        () ->
            !disposed
                && inputChanges.getOrDefault(m.name(), 0) == version
                && (input == null || ownsFocusTarget(input.field) && input.isCurrent());
    submit.change(
        m.name(),
        Optional.ofNullable(next),
        current,
        result -> finishChange(m, edit, structural, input, current.getAsBoolean(), result));
  }

  private boolean unchanged(Member member, MemberValue next) {
    return (next == null && isDraft(member))
        || (Objects.equals(value(member), next) && !isDraft(member));
  }

  private void stageChange(Member m, MemberValue next, boolean structural, ShapeId address) {
    expireShortenedListTarget(m, next);
    if (next == null) values.remove(m.name());
    else values.put(m.name(), next);
    clearError(address);
    if (structural) {
      rebuildLocalShapes();
      render();
      focusAfterLayout(focusTargets.get(m.name()));
    }
    updateSetupActions();
  }

  private void finishChange(
      Member m,
      MemberInputs.Edit edit,
      boolean structural,
      SubmittedInput input,
      boolean current,
      Submission result) {
    pending = false;
    var address = edit.address();
    var kit = edit.kit();
    var next = edit.value();
    var currentNumber = input == null ? null : input.number();
    if (currentNumber != null) currentNumber.setPending(false);
    MemberInputs.pending(kit, false);
    if (edit.unchecked() && result.applied()) uncheckedLevel.run();
    if (inheritedRequest != null && !inheritedRequest.keepAfter(edit, result.applied()))
      inheritedRequest = null;
    if (disposed) return;
    if (!result.applied()) {
      refuseChange(address, input, kit, currentNumber, current, result);
      return;
    }
    if (currentNumber != null) currentNumber.acceptInput();
    if (kit instanceof ReferenceList references
        && references.getClientProperty("studio.acceptReference") instanceof Runnable accept)
      accept.run();
    applyChange(m, address, next, structural, input);
    if (submittedInput == input) submittedInput = null;
  }

  private void applyChange(
      Member m, ShapeId address, MemberValue next, boolean structural, SubmittedInput input) {
    // The existing controls are bound to the values before this save is applied.
    var focus = structural ? captureStructuralFocus() : null;
    boolean removedPoints = shortenedPath(m, next);
    expireShortenedListTarget(m, next);
    // A text save can change the rows while the writer is finishing. Rebind its field through that
    // render so a later draft and selection survive alongside the now-accepted spelling.
    if (submittedInput == input
        && (!structural || input == null || !ValueControl.tracksText(input.field)))
      submittedInput = null;
    acceptValue(m, address, next, input);
    if (focus != null) refreshAfterStructuralChange(m, next, removedPoints, focus);
  }

  private void acceptValue(Member m, ShapeId address, MemberValue next, SubmittedInput input) {
    if (input != null) ValueControl.accept(input.field, input.text);
    if (next == null) values.remove(m.name());
    else values.put(m.name(), next);
    if (isDraft(m)) endDraft(SettingDraft.Ending.SAVED);
    clearError(address);
    ValueControl.refreshDesignUndo(focusTargets.get(m.name()));
    if (input != null && cellBlock(m)) cellControls.blockSaved(input.field);
  }

  private void refuseChange(
      ShapeId address,
      SubmittedInput input,
      JComponent kit,
      NumberField currentNumber,
      boolean current,
      Submission result) {
    if (result.inlineError() != null && (input == null || current)) {
      if (currentNumber != null) currentNumber.setInvalidMessage(result.inlineError());
      if (kit instanceof DescribedMenu<?> menu) menu.setInvalidMessage(result.inlineError());
      if (kit instanceof ReferenceList references)
        references.setInvalidMessage(result.inlineError());
      var refusal = refusalFor(address);
      if (refusal != null)
        refusal.show(result.inlineError(), input == null ? null : input.field, true);
      guidance.show(result.inlineError());
    }
  }

  private boolean shortenedPath(Member member, MemberValue next) {
    return horizontalPath(member)
        && next instanceof MemberValue.PositionsValue positions
        && positions.points().size() < rowCount(member);
  }

  private record StructuralFocus(
      Component owner,
      boolean insideForm,
      FocusedControl control,
      InheritedSettingRequest.Input inheritedInput) {}

  private StructuralFocus captureStructuralFocus() {
    var owner = focusOwner();
    // Unnamed controls, including the reset button, can own focus without a matching destination.
    return new StructuralFocus(
        owner,
        owner != null && ownsFocusTarget(owner),
        captureFocus(owner),
        captureInheritedInput());
  }

  private void refreshAfterStructuralChange(
      Member m, MemberValue next, boolean removedPoints, StructuralFocus focus) {
    if (localShapes) rebuildLocalShapes();
    if (removedPoints) resetPointSelection(m);
    var displaced = DisplacedFocus.before(focus.owner(), body);
    render(null, focus.inheritedInput());
    var matching = structuralFocusDestination(m, removedPoints, focus.control());
    var target = m.name().equals(requestedFocus) ? focusTargets.get(requestedFocus) : matching;
    if (target == null && next == null && focus.insideForm())
      target = focusTargets.getOrDefault(m.name(), addSetting);
    restoreFocus(focus.control(), displaced, matching, target);
  }

  private JComponent structuralFocusDestination(
      Member m, boolean removedPoints, FocusedControl focused) {
    if (focused == null) return null;
    var target = focused.target();
    if (removedPoints && target.pointInPath() && pathPoint(m, target.address()))
      return addressTargets.get(target.row());
    return focusDestination(target);
  }

  private void resetPointSelection(Member member) {
    var path = new ShapeId(member.name(), -1, null);
    shapes.current().filter(id -> pathPoint(member, id)).ifPresent(id -> shapes.select(path, this));
  }

  private void expireShortenedListTarget(Member member, MemberValue next) {
    // A shorter list can reuse the index of a removed row. The next row command needs a selection.
    if (activeTarget != null
        && activeTarget.member() == member
        && activeTarget.row() >= 0
        && rowCount(next) < rowCount(member))
      target(new ActionTarget(member, new ShapeId(member.name(), -1, null)));
  }

  private void rebuildLocalShapes() {
    var declarations =
        members.stream()
            .map(m ->
                new Member(
                    m.name(),
                    m.type(),
                    m.required(),
                    m.words(),
                    m.fields(),
                    Optional.ofNullable(value(m))
                        .map(v ->
                            new Member.Written(
                                v, m.written().map(Member.Written::range).orElse(null)))))
            .toList();
    shapes.rebuild(
        declarations, (m, s) -> s ? p(m).singularLabel() : p(m).label(), m -> p(m)::level);
  }

  private void focus(JComponent c) {
    focus(c, null);
  }

  private void focus(JComponent c, FieldSelection selection) {
    c.scrollRectToVisible(new Rectangle(0, 0, c.getWidth(), c.getHeight()));
    givenFocus = c;
    var request = inheritedRequestAt(c);
    if (c instanceof JTextField field) {
      if (request != null && (request.wantsFocus() || selection != null)) request.prepare(field);
      else if (selection != null) {
        var lifetime = inputs;
        selection.restoreOnFocus(field, () -> lifetime.isOpen() && ownsFocusTarget(field));
      }
    }
    if (request != null) request.requesting(c);
    if (!requestFocus.test(c)) {
      givenFocus = null;
      if (request != null) request.leave();
    } else if (c.isFocusOwner()) finishInheritedFocus(c);
  }

  private InheritedSettingRequest inheritedRequestAt(Component target) {
    var request = inheritedRequest;
    return request != null
            && request.isWritten()
            && target == focusTargets.get(request.address().member())
        ? request
        : null;
  }

  private void finishInheritedFocus(Component target) {
    var request = inheritedRequestAt(target);
    if (request != null) request.leave();
  }

  private void releaseInheritedField() {
    var request = inheritedRequest;
    if (request != null && request.prepared() != null && ownsFocusTarget(request.prepared()))
      request.restoreFocusPolicy();
  }

  private void focusAfterLayout(JComponent c) {
    revealAfterLayout(c, true);
  }

  private void revealAfterLayout(JComponent c, boolean takeFocus) {
    revealAfterLayout(c, takeFocus, () -> true, null);
  }

  private void revealAfterLayout(
      JComponent c, boolean takeFocus, BooleanSupplier focusAvailable, FieldSelection selection) {
    if (c == null) return;
    SwingUtilities.invokeLater(() -> {
      if (disposed || !ownsFocusTarget(c)) return;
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
                if (!disposed && ownsFocusTarget(c))
                  c.scrollRectToVisible(new Rectangle(0, 0, c.getWidth(), c.getHeight()));
              }
            });
      }
      if (takeFocus && c == focusTargets.get(requestedFocus)) requestedFocus = null;
    });
  }

  private boolean ownsFocusTarget(Component c) {
    return c == addSetting && c.getParent() != null || SwingUtilities.isDescendingFrom(c, this);
  }

  private void showPicker(String query) {
    if (inlineAdoption != null) {
      choose(inlineAdoption);
      return;
    }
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
              if (addSetting != null) focus(addSetting);
            });
    body.add(Ui.column(0, picker), BorderLayout.NORTH);
  }

  /// Decides, from the form's current state, what choosing `member` will do. The picker shows this
  /// value before the choice and `choose` performs exactly it.
  SettingChoice settingChoice(Member m) {
    if (cellControls != null && inPlaceOnly(m) && canAddSetting(m))
      return new SettingChoice.AdoptInPlace(m);
    if (!siteSettings() && value(m) == null && inherited(p(m), null).isPresent())
      return new SettingChoice.OverrideInherited(
          m, p(m).inherits().orElseThrow(), p(m).inheritedValue().orElseThrow());
    if (visible(m)) return new SettingChoice.RevealExisting(m);
    if (drawing != null && draws(m) && p(m).defaultValue().isEmpty())
      return new SettingChoice.StartDrawing(m);
    return draftChoice(m);
  }

  private SettingChoice draftChoice(Member m) {
    var initial = siteSettings() && scalar(m.type()) ? null : p(m).initial(m.type(), m.words());
    return initial == null || initial instanceof MemberValue.TextValue text && text.text().isEmpty()
        ? new SettingChoice.OpenDraft(m)
        : new SettingChoice.WriteStarting(m, initial);
  }

  private void choose(Member m) {
    if (!canChooseSetting(m)) return;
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
        var target = focusTargets.get(m.name());
        if (target != null) focusAfterLayout(target);
      }
      case SettingChoice.StartDrawing draw -> {
        requestedFocus = m.name();
        render();
        String reason = drawing.addReason(m.name());
        if (reason == null) drawing.add(m.name());
        else guidance.show(reason);
      }
      case SettingChoice.OpenDraft open -> {
        requestedFocus = m.name();
        startDraft(m, null);
      }
      case SettingChoice.WriteStarting start -> {
        requestedFocus = m.name();
        startDraft(m, start.initial());
      }
    }
  }

  private void writeInheritedSetting(Member member, MemberValue value, Component owner) {
    if (inheritedRequest != null) inheritedRequest.retire();
    var edit = MemberInputs.Edit.setting(member, value);
    inheritedRequest = new InheritedSettingRequest(member, edit);
    if (owner == null || picker != null && picker.isAncestorOf(owner))
      inheritedRequest.focusFrom(owner);
    render();
    submitEdit(member, edit, true);
  }

  private boolean canChooseSetting(Member member) {
    return !disposed && !pending && setUnavailable(member) == null && applies(member);
  }

  /// Opens the setting. A null `initial` opens an empty field and writes nothing.
  private void startDraft(Member member, MemberValue initial) {
    draft = new SettingDraft(member, initial, p(member));
    render();
    if (initial == null) focusAfterLayout(focusTargets.get(member.name()));
    else change(member, initial, true);
  }

  /// A choice lives for one query or dispatch. Reading its label never checks the view or builds
  /// the next collection value.
  private record FormAction(String label, Supplier<Runnable> resolve) {
    static FormAction ready(Runnable command) {
      return ready(null, command);
    }

    static FormAction ready(String label, Runnable command) {
      return new FormAction(label, () -> command);
    }

    static FormAction deferred(Supplier<Runnable> resolve) {
      return new FormAction(null, resolve);
    }

    FormAction when(BooleanSupplier available) {
      return new FormAction(label, () -> available.getAsBoolean() ? resolve.get() : null);
    }
  }

  public boolean canRunAction(String id) {
    return currentCommand(id) != null;
  }

  public String actionName(String id) {
    var action = actionChoice(id);
    return action == null ? null : action.label();
  }

  public void runAction(String id) {
    var command = currentCommand(id);
    if (command != null) command.run();
  }

  private boolean acceptsCommands() {
    return !disposed && !rendering && picker == null && !pending;
  }

  private Runnable currentCommand(String id) {
    if (!acceptsCommands()) return null;
    var action = actionChoice(id);
    return action == null ? null : action.resolve().get();
  }

  private FormAction actionChoice(String id) {
    var recovery = readOnlyAction;
    if (recovery != null && id.equals(recovery.getActionCommand()))
      return FormAction.ready(() -> recovery.doClick(0));
    if (id.equals(addSettingAction())) {
      var name = inlineAdoption == null ? null : "Adopt matching blocks";
      return FormAction.ready(name, needsSetup() ? this::startSetup : () -> showPicker(""))
          .when(() -> addSetting != null);
    }
    return switch (id) {
      case "inspector.saveRequiredSiteSettings" ->
          FormAction.ready(this::saveSetup).when(this::setupReady);
      case "inspector.cancelRequiredSiteSettings" ->
          FormAction.ready(this::cancelSetup).when(this::staging);
      default -> settingAction(id, activeTarget);
    };
  }

  private FormAction settingAction(String id, ActionTarget target) {
    return switch (id) {
      case "inspector.addReference",
          "inspector.removeReference",
          "inspector.pickReference",
          "inspector.cancelPick" ->
          referenceChoice(id, target);
      case "inspector.cancelSettingDraft" -> cancelDraftChoice(target);
      case "inspector.removeSetting" -> removeSettingChoice(target, false);
      case "inspector.removeSiteSetting" -> removeSettingChoice(target, true);
      case "inspector.removeField" -> removeFieldChoice(target, true);
      case "inspector.resetToSite" -> resetToSiteChoice(target);
      case "inspector.removeRow" -> removeRowChoice(target);
      case "inspector.addRow" -> addRowChoice(target);
      case "inspector.addShape" -> addShapeChoice(target);
      default -> spatialChoice(id, target);
    };
  }

  private boolean canEditTarget(Member member) {
    return member != null && canEditValues() && (!staging() || setup.required.contains(member));
  }

  private boolean canSet(Member member) {
    return canEditTarget(member) && editAvailability.unavailable(member.name(), false) == null;
  }

  private boolean canRemove(Member member) {
    return canEditTarget(member) && editAvailability.unavailable(member.name(), true) == null;
  }

  private FormAction referenceChoice(String id, ActionTarget target) {
    return FormAction.deferred(() -> {
      if (!(target == null ? canEditValues() : canSet(target.member()))) return null;
      var reference = inputs.references.active();
      return reference != null && reference.canRunAction(id) ? () -> reference.runAction(id) : null;
    });
  }

  private FormAction cancelDraftChoice(ActionTarget target) {
    if (target == null || !isDraft(target.member())) return null;
    var cancelled = draft;
    return FormAction.ready(
            () -> {
              if (draft == cancelled) endDraft(SettingDraft.Ending.CANCELED);
            })
        .when(() -> canSet(cancelled.member()));
  }

  /// The one place a draft ends. Each ending's effect on typed text and focus is stated on
  /// [SettingDraft].
  private void endDraft(SettingDraft.Ending ending) {
    var ended = draft;
    draft = null;
    switch (ending) {
      case SAVED, ELEMENT_GONE -> {}
      case CANCELED -> {
        inputChanged(ended.member(), null);
        render();
        if (addSetting != null) focus(addSetting);
      }
      case SUPERSEDED ->
          guidance.show(
              "The design changed. Studio closed the unsaved "
                  + p(ended.member()).label()
                  + " field.");
    }
  }

  private FormAction removeSettingChoice(ActionTarget target, boolean fromSite) {
    if (target == null || isDraft(target.member())) return null;
    var member = target.member();
    var current = value(member);
    boolean rows =
        (current instanceof MemberValue.RecordsValue
                || current instanceof MemberValue.ElementsValue)
            && rowCount(current) > 0;
    return FormAction.ready(resetLabel(member), () -> change(member, null, true))
        .when(() ->
            siteSettings() == fromSite
                && current != null
                && !member.required()
                && canRemove(member)
                && (fromSite || !rows || !applies(member)));
  }

  private FormAction resetToSiteChoice(ActionTarget target) {
    if (target == null) return null;
    if (target.row() >= 0) return removeFieldChoice(target, false);
    var member = target.member();
    return FormAction.ready(() -> change(member, null, true))
        .when(() -> !member.required() && value(member) != null && canRemove(member));
  }

  private FormAction removeFieldChoice(ActionTarget target, boolean nameInPalette) {
    if (target == null) return null;
    var member = target.member();
    var field = target.removableField(value(member));
    if (field == null) return null;
    var label = nameInPalette ? settingVerb(p(member).field(field.name()), false) : null;
    // Removing a field replaces the written record list, so it uses the setting's set permission.
    return FormAction.ready(label, () -> changeRecordField(target, null))
        .when(() -> canSet(member));
  }

  private void changeRecordField(ActionTarget target, MemberValue next) {
    // A list command reports its save against the setting. A field input has its own refusal row.
    var member = target.member();
    saveRecordField(member, target.address(), MemberInputs.Edit.setting(member, next));
  }

  private FormAction removeRowChoice(ActionTarget target) {
    if (target == null || target.row() < 0) return null;
    var member = target.member();
    var current = value(member);
    var label = member.type() == MemberType.POSITIONS ? "Remove point" : rowRemoveLabel(member);
    return FormAction.ready(label, () -> editList(member, current, target.row(), false))
        .when(() -> target.hasRow(current) && canSet(member));
  }

  private FormAction addRowChoice(ActionTarget target) {
    if (target == null) return null;
    var member = target.member();
    var current = value(member);
    boolean first = staging() && current == null && !scalar(member.type());
    var label = first ? "Set " + lower(p(member).label()) : listAddLabel(member);
    return FormAction.ready(
            label,
            first
                ? () -> change(member, p(member).initial(member.type(), member.words()), true)
                : () -> editList(member, current, target.row(), true))
        .when(() ->
            (first || isRowList(current)) && canSet(member) && (drawing == null || !draws(member)));
  }

  private static boolean isRowList(MemberValue value) {
    return value instanceof MemberValue.RecordsValue
        || value instanceof MemberValue.ElementsValue
        || value instanceof MemberValue.PositionsValue;
  }

  private void editList(Member member, MemberValue current, int row, boolean add) {
    var defaults =
        add && current instanceof MemberValue.RecordsValue
            ? p(member).recordDefaults(member)
            : Map.<String, MemberValue>of();
    change(
        member,
        MemberCollections.editRow(current, row, add, defaults, references.elements()),
        true);
  }

  private FormAction addShapeChoice(ActionTarget target) {
    if (target == null) return null;
    var member = target.member();
    var field = target.missingShapeField(value(member));
    if (field != null) {
      var address = target.address();
      var presentation = p(member).field(field.name());
      return FormAction.ready(
              "Add " + lower(presentation.label()),
              drawing == null
                  ? () ->
                      changeRecordField(target, presentation.initial(field.type(), field.words()))
                  : () -> drawing.redraw(address))
          .when(() -> canSet(member) && (drawing == null || drawing.pickReason(address) == null));
    }
    var label =
        member.type() == MemberType.RECORDS
            ? listAddLabel(member)
            : "Add " + lower(p(member).label());
    return FormAction.ready(label, () -> drawing.add(member.name()))
        .when(() ->
            drawing != null
                && canSet(member)
                && draws(member)
                && drawing.addReason(member.name()) == null);
  }

  private FormAction spatialChoice(String id, ActionTarget selection) {
    if (drawing == null) return null;
    return switch (id) {
      case "inspector.redraw" ->
          shapeChoice(
              selection,
              (member, shape) -> drawing.pickReason(shape.id()) == null,
              drawing::redraw);
      case "inspector.changeHeight" ->
          shapeChoice(selection, this::canChangeHeight, drawing::changeHeight);
      case "inspector.addPoint" ->
          shapeChoice(
              selection,
              (member, shape) -> drawing.addPointReason(shape.id()) == null,
              drawing::addPoint);
      case "inspector.pickLevel" -> FormAction.deferred(() -> levelCommand(selection));
      default -> null;
    };
  }

  private FormAction shapeChoice(
      ActionTarget selection,
      BiPredicate<Member, ElementShapes.Shape> allowed,
      Consumer<ShapeId> draw) {
    return FormAction.deferred(() -> {
      var target = spatialTarget(selection);
      if (target == null || !canSet(target.member())) return null;
      var member = target.member();
      var address = target.address();
      boolean recordLevel = address.field() != null && levelAt(member, address) != null;
      var shape = geometryAt(member, address, recordLevel);
      return shape != null && allowed.test(member, shape) ? () -> draw.accept(shape.id()) : null;
    });
  }

  private boolean canChangeHeight(Member member, ElementShapes.Shape geometry) {
    return !(geometry.kind() == ElementShapes.ShapeKind.BOX && boxFootprint(member, geometry.id()))
        && !horizontalPath(member)
        && drawing.changeHeightReason(geometry.id()) == null;
  }

  private Runnable levelCommand(ActionTarget selection) {
    var target = spatialTarget(selection);
    if (target == null || !canSet(target.member())) return null;
    var member = target.member();
    var level = levelAt(member, target.address());
    if (level == null && selection != null) {
      var geometry = geometryAt(member, target.address(), false);
      if (geometry != null) level = rowLevel(member, geometry.id());
    }
    if (level == null) return null;
    var id = level.id();
    if (!id.member().equals(member.name()) && !canSet(member(id.address()))) return null;
    return drawing.pickLevelReason(id) == null ? () -> drawing.pickLevel(id) : null;
  }

  private ActionTarget spatialTarget(ActionTarget selection) {
    return selection == null ? targetAt(shapes.current().orElse(null)) : selection;
  }

  private int rowCount(Member member) {
    return rowCount(value(member));
  }

  private static int rowCount(MemberValue value) {
    return switch (value) {
      case MemberValue.RecordsValue records -> records.rows().size();
      case MemberValue.ElementsValue references -> references.names().size();
      case MemberValue.PositionsValue positions -> positions.points().size();
      case null, default -> 0;
    };
  }

  private static String lower(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  private String listAddLabel(Member member) {
    return "Add "
        + (member.type() == MemberType.POSITIONS ? "points" : lower(p(member).singularLabel()));
  }

  private static JComponent named(Container parent, String name) {
    for (var c : parent.getComponents()) {
      if (c instanceof JComponent found && name.equals(c.getName())) return found;
      if (c instanceof Container child) {
        var found = named(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private void restore(MemberForm previous) {
    var owner = focusOwner();
    var focused = previous.captureFocus(owner);
    // The host removes the predecessor after this form is built, which displaces its focus.
    var displaced = DisplacedFocus.before(owner, previous);
    restoreSetup(previous);
    restoreDraft(previous);
    restoreActionTarget(previous);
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

  private void observeInheritedReplacement(Component owner) {
    var request = inheritedRequest;
    var field =
        !disposed && requestedFocus == null ? focusTargets.get(request.address().member()) : null;
    request.replacing(field, owner, body);
  }

  private void restoreSetup(MemberForm previous) {
    if (!previous.staging() || !editable() || !needsSetup()) return;
    setup.open = true;
    for (var member : setup.required) {
      var value = previous.values.get(member.name());
      if (value != null) values.put(member.name(), value);
    }
    setup.invalid.addAll(previous.setup.invalid);
    rebuildLocalShapes();
  }

  private void restoreDraft(MemberForm previous) {
    var addition = previous.draft;
    if (addition == null || !canEditValues()) return;
    var member = matchingMember(addition.member());
    var carried =
        addition.carry(
            member,
            member == null ? null : p(member),
            member != null && value(member) == null,
            member != null && applies(member));
    switch (carried) {
      case SettingDraft.Carry.Continues(var next) -> draft = next;
      case SettingDraft.Carry.Ended(var ending) -> {
        draft = addition;
        endDraft(ending);
      }
    }
  }

  private void restoreActionTarget(MemberForm previous) {
    var selection = previous.activeTarget;
    if (selection == null) return;
    var member = matchingMember(selection.member());
    if (member == null || !(visible(member) || staging() && setup.required.contains(member)))
      return;
    var address = selection.address();
    // A replacement cannot prove which row an index now denotes if the list changed.
    if (selection.row() >= 0 && !previous.textBinding(address).matches(textBinding(address)))
      address = new ShapeId(member.name(), -1, null);
    activeTarget = new ActionTarget(member, address);
  }

  private Member matchingMember(Member previous) {
    return members.stream().filter(previous::sameDeclarationAs).findFirst().orElse(null);
  }

  private static Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  /// A name locates the control within its row. The address prevents a matching name elsewhere from
  /// inheriting either an edit or a queued save.
  private record FocusTarget(String name, ShapeId row, ShapeId address) {
    boolean pointInPath() {
      return row != null && row.row() < 0 && address.row() >= 0 && address.field() == null;
    }
  }

  record TextBinding(
      Member member,
      MemberPresentation presentation,
      MemberValue written,
      Optional<MemberValue> siteDefault) {
    boolean matches(TextBinding next) {
      // Row indexes are positional. A row edit depends on the complete written list.
      return sameControl(next) && Objects.equals(written, next.written);
    }

    boolean sameControl(TextBinding next) {
      return next != null
          && member.sameDeclarationAs(next.member)
          && presentation.equals(next.presentation)
          && siteDefault.equals(next.siteDefault);
    }
  }

  private record RejectedText(String message, Span bounds, boolean submission) {}

  private record FocusedControl(
      FocusTarget target, FieldSelection selection, TextBinding binding, RejectedText refusal) {}

  private FocusTarget focusTarget(Component component) {
    if (component == null || component.getName() == null || !ownsFocusTarget(component))
      return null;
    var row =
        shapeRows.entrySet().stream()
            .filter(entry -> SwingUtilities.isDescendingFrom(component, entry.getValue()))
            .map(Map.Entry::getKey)
            .findFirst()
            .orElse(null);
    var address =
        addressTargets.entrySet().stream()
            .filter(entry -> component == entry.getValue())
            .map(Map.Entry::getKey)
            .findFirst()
            .orElse(row);
    if (component instanceof JComponent c && c.getClientProperty("address") instanceof ShapeId id)
      address = id;
    return new FocusTarget(component.getName(), row, address);
  }

  private FocusedControl captureFocus(Component owner) {
    var target = focusTarget(owner);
    if (target == null) return null;
    var binding = textBinding(target.address());
    if (!(owner instanceof JTextField field))
      return new FocusedControl(target, null, binding, null);
    var error = target.address() == null ? null : refusalFor(target.address());
    return new FocusedControl(
        target,
        new FieldSelection(field),
        binding,
        error == null ? null : error.forField(field, siteBounds));
  }

  private TextBinding textBinding(ShapeId address) {
    var member = member(address);
    return member == null
        ? null
        : new TextBinding(member, p(member), values.get(member.name()), siteDefault(member));
  }

  private void restoreFocus(FocusedControl focused, DisplacedFocus displaced) {
    var destination = restoredDestination(focused);
    var target = destination;
    if (picker == null && requestedFocus != null)
      target = focusTargets.getOrDefault(requestedFocus, destination);
    restoreFocus(focused, displaced, destination, target);
  }

  private void restoreFocus(
      FocusedControl focused, DisplacedFocus displaced, JComponent matching, JComponent target) {
    try {
      revealRestored(focused, displaced, matching, target);
    } finally {
      // Queued after the reveal, so the handoff stays open until that request is made.
      SwingUtilities.invokeLater(displaced::close);
    }
  }

  private void revealRestored(
      FocusedControl focused, DisplacedFocus displaced, JComponent matching, JComponent target) {
    var request = inheritedRequest;
    var inherited = inheritedFocusDestination(request);
    if (inherited != null) target = inherited;
    if (target == null || !target.isEnabled()) return;
    FieldSelection selection = null;
    if (target == matching && target instanceof JTextField field) {
      selection = restoreText(focused, field);
      // The picker may have carried a draft into this field before restoring focus.
      if (selection == null && inheritedRequestAt(field) != null)
        selection = new FieldSelection(field);
    }
    BooleanSupplier focusAvailable = inherited == null ? displaced : request::canTakeFocus;
    revealAfterLayout(target, true, focusAvailable, selection);
  }

  private JComponent inheritedFocusDestination(InheritedSettingRequest request) {
    if (request == null || !request.isWritten() || !request.canTakeFocus()) return null;
    var target = focusTargets.get(request.address().member());
    if (target != null && target.isEnabled()) return target;
    request.leave();
    return null;
  }

  private JComponent restoredDestination(FocusedControl focused) {
    if (focused == null) return null;
    var target = focused.target();
    if (target.pointInPath() && !focused.binding().matches(textBinding(target.address())))
      return addressTargets.get(target.row());
    return focusDestination(target);
  }

  private JComponent focusDestination(FocusTarget target) {
    if (target == null) return null;
    if (target.equals(focusTarget(addSetting))) return addSetting;
    var exact = addressTargets.get(target.address());
    if (target.equals(focusTarget(exact))) return exact;
    var scope = target.row() == null ? this : shapeRows.get(target.row());
    if (scope == null) return null;
    var found = target.name().equals(scope.getName()) ? scope : named(scope, target.name());
    return target.equals(focusTarget(found)) ? found : null;
  }

  private FieldSelection restoreText(FocusedControl focused, JTextField field) {
    var selection = focused.selection();
    if (selection == null) return null;
    var address = focused.target().address();
    var binding = focused.binding();
    if (binding != null) {
      if (!binding.matches(textBinding(address))) return null;
      if (field.isEnabled() && field.isEditable()) {
        if (!selection.matches(field)) field.setText(selection.spelling());
        restoreRefusal(address, field, focused.refusal());
      }
    }
    return selection.apply(field) ? selection : null;
  }

  private void restoreRefusal(ShapeId address, JTextField field, RejectedText saved) {
    if (saved == null || !Objects.equals(siteBounds, saved.bounds())) return;
    var refusal = refusalFor(address);
    var number = numberOf(field);
    if (number != null) {
      // A level's live range runs when its text is restored, using the successor's reachability.
      if ((!saved.submission() && levelAt(address) != null) || number.invalidMessage() != null)
        return;
      number.setInvalidMessage(saved.message());
    }
    if (refusal != null) refusal.show(saved.message(), field, saved.submission());
  }

  private static NumberField numberOf(JTextField field) {
    return field != null
            && field.getClientProperty("studio.numberField") instanceof NumberField number
        ? number
        : null;
  }
}
