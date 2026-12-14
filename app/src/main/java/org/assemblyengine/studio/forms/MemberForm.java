package org.assemblyengine.studio.forms;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingValue;
import org.assemblyengine.studio.serve.WorkspaceClient.ValueSource;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.LevelValidation;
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
import org.assemblyengine.studio.ui.kit.SegmentedChoice;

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
  private final List<String> elements;
  private final String readOnly;
  private final Submit submit;
  private final Consumer<String> actions;
  private final MemberPresentation.Provider presentation;
  private final ElementShapes shapes;
  private final ShapeDrawing drawing;
  private final Consumer<JComponent> requestFocus;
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
  private javax.swing.JTextField submittingInput;
  private JComponent submittingKit;
  private ShapeId submittingAddress;
  private ShapeId changeAddress;
  private SubmittedInput submittedInput;

  private static final class SubmittedInput {
    final String text;
    javax.swing.JTextField field;

    SubmittedInput(javax.swing.JTextField field) {
      this.field = field;
      text = field.getText();
    }
  }

  private record Refusal(JPanel row, Prose text) {
    void show(String message) {
      text.setText(message);
      text.setToolTipText(message);
      text.getAccessibleContext().setAccessibleName(message);
      text.setVisible(message != null);
      row.setVisible(message != null);
    }
  }

  private final Map<ShapeId, JComponent> addressTargets = new HashMap<>();
  private final Map<ShapeId, JPanel> shapeRows = new HashMap<>();
  private final Map<ShapeId, JButton> shapeRemoves = new HashMap<>();
  private ShapeId lastSelection;
  private ShapeId focusedShape;
  private ShapeSummary columns;
  private final List<Runnable> drawGates = new ArrayList<>();
  private final java.util.Set<String> helpTexts = new java.util.LinkedHashSet<>();
  private final JLabel help = Ui.small(" ", "text-secondary");
  private Consumer<String> showHelp = s -> help.setText(s.isEmpty() ? " " : Html.literal(s));
  private final Runnable unsubscribe;
  private final JPanel body = new StudioPanel(new BorderLayout());
  private Member active;
  private int activeRow = -1;
  private ShapeId activeShape;
  private LevelId activeLevel;
  private Runnable showShapeTab = () -> {};
  private BiFunction<Consumer<String>, Runnable, Registration> pickReference;
  private Registration referencePick;
  private ReferenceList activeReference;
  private Map<String, ReferenceList.Reference> referenceDetails = Map.of();
  private Supplier<String> gripFocusReason;
  private Span siteBounds;
  private Consumer<JComponent> mountSelection;
  private ShapeId displayedAddress;
  private final Map<String, SettingValue> siteValues;
  private final SiteSetup setup;
  private long lastInteraction;
  private final Map<String, Integer> inputChanges = new HashMap<>();
  private int inputVersion;
  private Runnable inputChanged = () -> {};
  private JButton readOnlyAction;
  private ChoiceRepair choiceRepair;
  private boolean pending;
  private boolean initializing;
  private boolean rendering;
  private boolean disposed;
  private SettingPicker picker;
  private JButton addSetting;
  private Consumer<JButton> headerAction;
  private Member draft;
  private String selectOnFocus;
  private String requestedFocus;
  private MemberValue draftValue;
  private int revision;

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
    this(
        members,
        elements,
        readOnly,
        submit,
        actions,
        presentation,
        shapes,
        drawing,
        JComponent::requestFocusInWindow);
  }

  /// @param requestFocus how the form hands keyboard focus to a component it rebuilt or revealed;
  ///   tests that have no window pass a stand-in that delivers the focus events a window would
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
        elements,
        readOnly,
        submit,
        actions,
        presentation,
        shapes,
        drawing,
        requestFocus,
        null,
        null,
        false);
  }

  private MemberForm(
      List<Member> members,
      List<String> elements,
      String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      ElementShapes shapes,
      ShapeDrawing drawing,
      Consumer<JComponent> requestFocus,
      Map<String, SettingValue> siteValues,
      SiteSetup setup,
      boolean deferRender) {
    super(new BorderLayout());
    this.members = members;
    this.elements = elements;
    this.readOnly = readOnly;
    this.submit = submit;
    this.actions = actions;
    this.presentation = presentation;
    this.drawing = drawing;
    this.requestFocus = requestFocus;
    this.siteValues = siteValues;
    this.setup = setup;
    initializing = deferRender;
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
    help.setName("settingHelp");
    add(Ui.column(StudioTheme.px("space-2"), body, help), BorderLayout.NORTH);
    render();
    unsubscribe = this.shapes.listen(this::shapeChanged);
  }

  /// Configures the host and restores disclosures before building any of the controls.
  public static MemberForm elementSettings(
      List<Member> members,
      List<String> elements,
      String readOnly,
      Submit submit,
      Consumer<String> actions,
      MemberPresentation.Provider presentation,
      ElementShapes shapes,
      ShapeDrawing drawing,
      Consumer<JComponent> requestFocus,
      Consumer<MemberForm> configure,
      MemberForm previous) {
    var form =
        new MemberForm(
            members,
            elements,
            readOnly,
            submit,
            actions,
            presentation,
            shapes,
            drawing,
            requestFocus,
            null,
            null,
            true);
    configure.accept(form);
    form.initializing = false;
    if (previous == null) form.render();
    else form.restoreFrom(previous);
    return form;
  }

  /// A new retained reply can rebind this form when its displayed values already match.
  public boolean displays(List<Member> declarations) {
    if (disposed || declarations.size() != members.size()) return false;
    for (int i = 0; i < declarations.size(); i++) {
      var old = members.get(i);
      var current = declarations.get(i);
      if (!old.name().equals(current.name())
          || old.type() != current.type()
          || old.required() != current.required()
          || !old.words().equals(current.words())
          || !old.fields().equals(current.fields())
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
    return new MemberForm(
        members,
        elements,
        readOnly,
        submit,
        actions,
        presentation,
        null,
        null,
        JComponent::requestFocusInWindow,
        effective,
        required.isEmpty() ? null : new SiteSetup(required, create),
        false);
  }

  public record ChoiceRepair(String member, String message, Consumer<String> choose) {}

  /// Repairs one exact invalid source value without enabling edits to the retained settings.
  public void choiceRepair(ChoiceRepair repair) {
    if (Objects.equals(choiceRepair, repair)) return;
    choiceRepair = repair;
    render();
  }

  public void onReadOnlyAction(JButton action) {
    if (action == null) return;
    readOnlyAction = action;
    render();
  }

  public void onInputChanged(Runnable listener) {
    inputChanged = listener;
  }

  public void onPickReference(BiFunction<Consumer<String>, Runnable, Registration> picker) {
    pickReference = picker;
    render();
  }

  /// Finds an extension's pictures for one of this form's element settings, by the setting's name.
  @FunctionalInterface
  public interface SettingPictures {
    SettingPictures NONE = member -> Optional.empty();

    /// The pictures for the setting `member`, or empty when no extension pictures it.
    Optional<
            java.util.function.Function<
                String, Optional<org.assemblyengine.studio.api.Contributions.Picture>>>
        forSetting(String member);
  }

  private SettingPictures pictures = SettingPictures.NONE;

  /// Reads the extensions' pictures for element settings. A single element setting an extension
  /// pictures is picked from tiles instead of a list; every other setting keeps its list.
  public void pictures(SettingPictures source) {
    pictures = Objects.requireNonNull(source);
    render();
  }

  public void referenceDetails(Map<String, ReferenceList.Reference> details) {
    referenceDetails = Map.copyOf(details);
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
    render();
  }

  public boolean showSetting(String name) {
    var member = members.stream().filter(m -> m.name().equals(name)).findFirst().orElse(null);
    if (member == null) return false;
    return revealAddress(new ShapeId(name, -1, null));
  }

  public boolean revealShape(ShapeId id) {
    if (!shapeRows.containsKey(id)) return false;
    return revealAddress(id);
  }

  public boolean revealAddress(ShapeId id) {
    var member = member(id);
    if (disposed || member == null) return false;
    if (picker != null) render();
    var target = addressTargets.get(id);
    if (target == null) target = focusTargets.get(id.member());
    // A message can refer to an unset optional setting without writing it.
    if (target == null && canAddSetting(member) && addSetting != null) {
      showPicker();
      picker.search.setText(p(member).label());
      return true;
    }
    if (target == null) return false;
    selectAddress(id);
    focusAfterLayout(target);
    return true;
  }

  public void dispose() {
    disposed = true;
    if (referencePick != null) referencePick.close();
    referencePick = null;
    if (submittedInput != null) ValueControl.cancelPendingSave(submittedInput.field, null);
    revision++;
    inputChanged.run();
    unsubscribe.run();
  }

  /// Keeps save feedback with its setting, even when this form lays its fields out again.
  public void saveProgress(String member, EditSaveProgress progress) {
    String message = progress.message();
    if (submittedInput != null)
      ValueControl.cancelPendingSave(
          submittedInput.field,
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
    var row = refusal == null ? null : refusal.row();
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
    showHelp = listener;
    help.setVisible(false);
  }

  /// Every help line hovering or focusing a row of this form can show, so the host can keep room
  /// for the longest and a hover never moves the form.
  public List<String> helpTexts() {
    return List.copyOf(helpTexts);
  }

  public interface CellControls {
    JComponent block(javax.swing.JTextField field);

    JComponent adoption(JButton toggle, boolean adopted);
  }

  private CellControls cellControls;
  private Member inlineAdoption;

  public void cellControls(CellControls controls) {
    cellControls = controls;
  }

  public void onHeaderAction(Consumer<JButton> mount) {
    headerAction = mount;
    render();
  }

  public void refreshDrawingAvailability() {
    drawGates.forEach(Runnable::run);
  }

  public void setSiteBounds(Span bounds) {
    siteBounds = bounds;
    refreshDrawingAvailability();
  }

  public void onSelectionStrip(Consumer<JComponent> mount) {
    mountSelection = mount;
    refreshSelectionStrip();
  }

  private MemberPresentation p(Member member) {
    return labels.get(member.name());
  }

  private MemberValue value(Member m) {
    return m == draft ? draftValue : values.get(m.name());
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
    if (!siteSettings() || member == draft || value(member) != null) return Optional.empty();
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
            && (draft == m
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
      java.util.function.Function<String, MemberPresentation> siblingPresentation,
      java.util.function.Function<String, MemberValue> siblingValue) {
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
    return value(m) == null && draft != m && applies(m);
  }

  private static Optional<String> inherited(MemberPresentation p, MemberValue written) {
    return written == null && p.inheritedValue().isPresent() ? p.inherits() : Optional.empty();
  }

  private String addSettingAction() {
    return siteSettings() ? "inspector.addSiteSetting" : "inspector.addSetting";
  }

  private String removeSettingAction(Member member) {
    if (draft == member) return "inspector.cancelSettingDraft";
    return siteSettings() ? "inspector.removeSiteSetting" : "inspector.removeSetting";
  }

  private void render() {
    if (initializing) return;
    resetRenderedForm();
    var rows = new ArrayList<Component>();
    var unset =
        staging() ? List.<Member>of() : members.stream().filter(this::canAddSetting).toList();
    var set = staging() ? setup.required : members.stream().filter(this::visible).toList();
    addSettingControls(rows, unset, set);
    addMemberGroups(rows, set);
    placeAddSetting(rows, unset, set);
    if (staging()) rows.add(setupActions());
    var page = Ui.column(StudioTheme.px("space-2"), rows.toArray(Component[]::new));
    bindSetupCancel(page);
    body.add(page, BorderLayout.NORTH);
    if (submittedInput != null
        && named(page, submittedInput.field.getName()) instanceof javax.swing.JTextField field) {
      var previous = submittedInput.field;
      submittedInput.field = field;
      ValueControl.restoreSaveInput(previous, field);
    }
    if (savingMember != null) mountSaveProgress();
    rendering = false;
    lastSelection = shapes.current().orElse(null);
    highlight();
    refreshSelectionStrip();
    refreshDrawingAvailability();
    revalidate();
    repaint();
  }

  private void resetRenderedForm() {
    if (referencePick != null) referencePick.close();
    referencePick = null;
    activeReference = null;
    rendering = true;
    revision++;
    body.removeAll();
    shapeRows.clear();
    errors.clear();
    addressTargets.clear();
    shapeRemoves.clear();
    helpTexts.clear();
    focusTargets.clear();
    drawGates.clear();
    columns = ShapeSummary.measure(this, shapes.shapes());
    picker = null;
  }

  private void addSettingControls(List<Component> rows, List<Member> unset, List<Member> set) {
    addSetting = null;
    if (!editable()) {
      rows.add(settingNote(readOnly));
      if (readOnlyAction != null) rows.add(Ui.row(0, readOnlyAction));
    }
    if (staging())
      rows.add(settingNote("Fill in the required settings, then save them to settings.ae."));
    if (editable() && !unset.isEmpty()) {
      addSetting =
          Buttons.link(
              siteSettings() ? "Add site setting…" : "Add setting", Buttons.Height.COMPACT);
      addSetting.setName(siteSettings() ? "addSiteSetting" : "addSetting");
      addSetting.addActionListener(e -> {
        touch();
        actions.accept(addSettingAction());
      });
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

  private void placeAddSetting(List<Component> rows, List<Member> unset, List<Member> set) {
    inlineAdoption =
        cellControls != null
                && addSetting != null
                && unset.size() == 1
                && inPlaceOnly(unset.getFirst())
            ? unset.getFirst()
            : null;
    if (inlineAdoption != null) {
      if (headerAction != null) headerAction.accept(null);
      rows.add(cellControls.adoption(addSetting, false));
    } else if (headerAction != null) headerAction.accept(addSetting);
    else if (addSetting != null && siteSettings()) rows.addFirst(line(addSetting));
    else if (addSetting != null && !set.isEmpty()) rows.add(line(addSetting));
  }

  private void bindSetupCancel(JComponent page) {
    if (staging()) {
      page.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
          .put(
              javax.swing.KeyStroke.getKeyStroke("ESCAPE"), "inspector.cancelRequiredSiteSettings");
      page.getActionMap()
          .put(
              "inspector.cancelRequiredSiteSettings",
              new javax.swing.AbstractAction() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent event) {
                  touch();
                  actions.accept("inspector.cancelRequiredSiteSettings");
                }
              });
    }
  }

  private JComponent setupActions() {
    setup.save = Buttons.primary("Save site settings", Buttons.Height.COMPACT);
    setup.save.setName("saveRequiredSiteSettings");
    setup.save.addActionListener(e -> {
      touch();
      actions.accept("inspector.saveRequiredSiteSettings");
    });
    setup.cancel = Buttons.link("Cancel", Buttons.Height.COMPACT);
    setup.cancel.setName("cancelRequiredSiteSettings");
    setup.cancel.addActionListener(e -> {
      touch();
      actions.accept("inspector.cancelRequiredSiteSettings");
    });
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
      if (!complete(value(member))) return false;
    }
    return true;
  }

  private static boolean complete(MemberValue value) {
    return switch (value) {
      case null -> false;
      case MemberValue.TextValue text -> !text.text().isBlank();
      case MemberValue.ElementsValue refs -> refs.names().stream().noneMatch(String::isBlank);
      case MemberValue.RecordsValue records ->
          records.rows().stream()
              .allMatch(row -> row.values().stream().allMatch(MemberForm::complete));
      default -> true;
    };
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
    p.description()
        .filter(description -> !description.isBlank())
        .ifPresent(description -> rows.add(settingNote(description)));
    if (!errors.containsKey(memberAddress)) rows.add(refusalRow(memberAddress, false));
    return Ui.column(0, rows.toArray(Component[]::new));
  }

  private void referenceRows(
      List<Component> rows, Member m, MemberPresentation p, MemberValue value) {
    var refs =
        (MemberValue.ElementsValue) (value == null ? p.inheritedValue().orElseThrow() : value);
    var address = new ShapeId(m.name(), -1, null);
    var title = Ui.small(Html.literal(p.label()), "text-secondary");
    var reference =
        referenceControl(
            m, "field-" + m.name(), p, refs, true, address, true, next -> change(m, next, true));
    if (p.inherits().isPresent())
      rows.add(line(title, valueSource(reference, p, m.type(), value, address)));
    else rows.add(line(title));
    focusTargets.put(m.name(), reference.focusTarget());
    addressTargets.put(address, reference.focusTarget());
    rows.add(reference);
  }

  private JComponent requiredCollection(Member m, MemberPresentation p) {
    var add =
        Buttons.secondary(
            "Set " + p.label().toLowerCase(java.util.Locale.ROOT), Buttons.Height.COMPACT);
    add.setName("set-required-" + m.name());
    add.addActionListener(e -> {
      activate(m, -1, null);
      actions.accept("inspector.addRow");
    });
    focusTargets.put(m.name(), add);
    var label = line(add, Ui.small("Required", "text-secondary"));
    return p.description()
        .map(description -> Ui.column(0, label, settingNote(description)))
        .orElse(label);
  }

  private JComponent inactiveCollection(
      Member m, MemberPresentation p, MemberValue value, String inactive, ShapeId memberAddress) {
    var rows = new ArrayList<Component>();
    var title = Ui.label(Html.literal(p.label()), "text-primary");
    rows.add(canEditValues() && !m.required() ? line(title, remove(m, -1)) : line(title));
    if (value instanceof MemberValue.BoxValue || value instanceof MemberValue.PositionsValue) {
      rows.add(settingNote(ShapeNumbers.summary(value)));
    } else {
      inactiveRows(rows, m, value);
    }
    rows.add(settingNote(inactive));
    rows.add(refusalRow(memberAddress, false));
    p.description()
        .filter(description -> !description.isBlank())
        .ifPresent(description -> rows.add(settingNote(description)));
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
    var recordGrid = new FormLine.Grid();
    for (var field : m.fields()) {
      recordField(rows, m, p, record, index, field, hasShape, recordGrid);
    }
  }

  private void recordField(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      Map<String, MemberValue> record,
      int index,
      Member.Field field,
      boolean hasShape,
      FormLine.Grid recordGrid) {
    var inactiveField = unusedWhen(m, field, record);
    if (inactiveField != null && !record.containsKey(field.name())) return;
    if (!canEditValues()
        && !record.containsKey(field.name())
        && inherited(p.field(field.name()), null).isEmpty()) return;
    if (field.type() == MemberType.BOX || field.type() == MemberType.POSITIONS) {
      recordGeometryField(rows, m, p, record, index, field, inactiveField);
    } else if (!hasShape) {
      fieldRows(
          rows::add, m, index, field, record.get(field.name()), inactiveField, recordGrid, true);
    } else {
      fieldDescription(rows::add, p.field(field.name()));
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
      rows.add(indented(Ui.column(0, inactiveGeometry, settingNote(inactiveField))));
      return;
    }
    if (canEditValues() && !record.containsKey(field.name())) {
      var id = new ShapeId(m.name(), index, field.name());
      var fp = p.field(field.name());
      var add =
          Buttons.link(
              "Add " + fp.label().toLowerCase(java.util.Locale.ROOT), Buttons.Height.COMPACT);
      track(add, m, index, id, fp.help());
      add.addActionListener(e -> {
        activate(m, id.row(), id);
        actions.accept("inspector.addShape");
      });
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
    var editor = scalarEditor(m, p, value, inactive, repair, address);
    var target = focusControl(editor);
    title.setLabelFor(target);
    var fallback = defaultValue.or(() -> inherited(p, value).flatMap(key -> p.inheritedValue()));
    if (value == null && fallback.isPresent() && !(editor instanceof NumberField))
      showPlaceholder(editor, p, m.type(), fallback.get(), inherited(p, value).isPresent());
    parts.add(editor);
    focusTargets.put(m.name(), target);
    addressTargets.put(address, target);
    track(target, m, -1, null, p.help());
    configureText(editor, m, address, p, m.type());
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
      ordinaryScalarRows(rows, m, p, value, inactive, parts, editor, reset, repair, address);
    }
  }

  private JButton scalarReset(Member member, MemberValue value) {
    return canEditValues() && (draft == member || (value != null && !member.required()))
        ? remove(member, -1)
        : null;
  }

  private JComponent scalarEditor(
      Member m,
      MemberPresentation p,
      MemberValue value,
      String inactive,
      ChoiceRepair repair,
      ShapeId address) {
    return repair != null
        ? repairPicker(m, p, repair)
        : control(
            m,
            "field-" + m.name(),
            p,
            m.type(),
            value,
            value == null,
            m.type() == MemberType.ELEMENT ? elements : m.words(),
            (next, unchecked) ->
                change(
                    m,
                    next,
                    !staging()
                        && (draft == m
                            || value == null
                            || m.type() == MemberType.CHOICE
                            || p.coordinate().isPresent()),
                    unchecked),
            address,
            inactive == null);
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
    if (cellControls != null
        && m.name().equals("block")
        && m.type() == MemberType.RESOURCE_ID
        && editor instanceof javax.swing.JTextField field
        && parts.size() == 2
        && repair == null) {
      rows.add(cellControls.block(field));
      rows.add(refusalRow(address, false));
      return true;
    }
    if (cellControls != null
        && inPlaceOnly(m)
        && reset != null
        && repair == null
        && value instanceof MemberValue.TextValue text
        && text.text().equals("in_place")) {
      var adoption = cellControls.adoption(reset, true);
      focusTargets.put(m.name(), reset);
      addressTargets.put(address, reset);
      rows.add(adoption);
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
    track(heading, m, -1, null, p.help());
    rows.add(reset != null ? line(heading, reset) : line(heading));
    if (reset != null) picker.onClear(() -> reset.doClick(0));
    rows.add(picker);
    rows.add(refusalRow(address, false));
    if (inactive != null) rows.add(settingNote(inactive));
    if (repair != null) errors.get(address).show(repair.message());
  }

  private void ordinaryScalarRows(
      List<Component> rows,
      Member m,
      MemberPresentation p,
      MemberValue value,
      String inactive,
      List<Component> parts,
      JComponent editor,
      JButton reset,
      ChoiceRepair repair,
      ShapeId address) {
    var scalar = new FormRow(Html.literal(p.label()), editor);
    if (parts.size() > 2)
      scalar.setMeta(
          Ui.row(
              StudioTheme.px("space-4"), parts.subList(2, parts.size()).toArray(Component[]::new)));
    if (reset != null) {
      scalar.setFocusable(true);
      track(scalar, m, -1, null, p.help());
      bind(scalar, "DELETE", removeSettingAction(m), () -> reset.doClick(0));
    }
    track(scalar.label(), m, -1, null, p.help());
    rows.add(scalar);
    rows.add(refusalRow(address, false));
    var unchecked = uncheckedNote(address, p, value, false);
    if (unchecked != null) rows.add(unchecked);
    if (inactive != null) rows.add(settingNote(inactive));
    if (repair != null) errors.get(address).show(repair.message());
  }

  private void inactiveRows(List<Component> rows, Member member, MemberValue value) {
    var display = p(member);
    if (value instanceof MemberValue.RecordsValue records) {
      for (int i = 0; i < records.rows().size(); i++) {
        var row = records.rows().get(i);
        rows.add(settingNote(display.rowName(i)));
        for (var field : member.fields()) {
          var saved = row.get(field.name());
          if (saved == null) continue;
          var format = display.field(field.name());
          rows.add(settingNote(format.label() + ": " + format.display(field.type(), saved)));
        }
      }
    } else if (value instanceof MemberValue.ElementsValue refs) {
      for (int i = 0; i < refs.names().size(); i++)
        rows.add(
            settingNote(
                org.assemblyengine.studio.shapes.MemberNames.referenceRow(
                    refs.names().get(i), display.rowName(i), elements::contains)));
    }
    rows.add(
        ProblemDetails.disclosure(
            "inactive-" + member.name() + "-details",
            org.assemblyengine.studio.json.Json.encode(value.toJson())));
  }

  private static JComponent settingNote(String description) {
    var note = org.assemblyengine.studio.ui.Prose.small(description, "text-secondary");
    note.setFocusable(false);
    return note;
  }

  private static void showPlaceholder(
      JComponent editor,
      MemberPresentation p,
      MemberType type,
      MemberValue fallback,
      boolean inherited) {
    String text = p.display(type, fallback);
    if (editor instanceof javax.swing.JTextField field) {
      field.putClientProperty("JTextField.placeholderText", text);
      if (inherited) field.getAccessibleContext().setAccessibleDescription("Site value " + text);
    } else if (editor instanceof JLabel label) {
      label.setText(Html.literal(text));
      StudioTheme.fg(label, "text-muted");
    } else if (editor instanceof javax.swing.JComboBox<?> choice) {
      choice.putClientProperty("settingPlaceholder", text);
    }
  }

  private JComponent valueSource(
      JComponent field,
      MemberPresentation presentation,
      MemberType type,
      MemberValue value,
      ShapeId address) {
    var source =
        new org.assemblyengine.studio.ui.kit.ValueSource(
            field,
            value == null
                ? org.assemblyengine.studio.ui.kit.ValueSource.Source.SITE
                : org.assemblyengine.studio.ui.kit.ValueSource.Source.HERE,
            () -> {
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

  private JComponent repairPicker(
      Member member, MemberPresentation presentation, ChoiceRepair repair) {
    var options =
        member.words().stream()
            .map(word ->
                new DescribedMenu.Option<>(
                    word,
                    presentation.choiceLabel(word),
                    presentation
                        .choice(word)
                        .flatMap(MemberPresentation.Choice::description)
                        .orElse("")))
            .toList();
    var field = new DescribedMenu<>(presentation.label(), options, member.words().getFirst());
    field.setName("field-" + member.name());
    field.combo().setName("field-" + member.name());
    field.setUnset();
    field.setInvalidMessage(repair.message());
    field.onCommit(value -> {
      if (!disposed && choiceRepair == repair && member.words().contains(value))
        repair.choose().accept(value);
    });
    return field;
  }

  private JComponent control(
      Member m,
      String name,
      MemberPresentation p,
      MemberType type,
      MemberValue value,
      boolean optional,
      List<String> words,
      BiConsumer<MemberValue, Boolean> commit,
      ShapeId address,
      boolean enabled) {
    int stamp = revision;
    var at = address == null ? new ShapeId(m.name(), -1, null) : address;
    var save = controlSubmission(stamp, name, p, address, at, commit);
    Consumer<String> refuse =
        reason -> {
          if (stamp != revision) return;
          error(at, reason);
          if (staging()) {
            setup.invalid.add(name);
            updateSetupActions();
          }
        };
    JComponent field;
    if (type == MemberType.INTEGER || type == MemberType.NUMBER) {
      field = numberControl(m, name, p, type, value, optional, address, enabled, save, refuse);
    } else if (type == MemberType.CHOICE) {
      field = choiceControl(m, name, p, value, words, address, enabled, save);
    } else if (type == MemberType.ELEMENT) {
      var picker = pictureControl(m, name, p, value, enabled, save);
      field =
          picker != null
              ? picker
              : referenceControl(
                  m, name, p, value, optional, at, enabled, next -> save.accept(null, next));
    } else {
      field =
          ValueControl.create(
              name, p, type, value, optional, canEditValues() && enabled, staging(), save, refuse);
    }
    trackInput(field, m);
    return field;
  }

  private BiConsumer<javax.swing.JTextField, MemberValue> controlSubmission(
      int stamp,
      String name,
      MemberPresentation p,
      ShapeId address,
      ShapeId at,
      BiConsumer<MemberValue, Boolean> commit) {
    return (input, next) -> {
      if (stamp != revision) return;
      boolean unchecked = false;
      if (next != null && p.coordinate().filter("y"::equals).isPresent()) {
        var outside = ShapeNumbers.outsideY(next, siteBounds);
        if (outside == null && address != null && drawing != null && !staging()) {
          var check =
              drawing.reachableLevels(
                  new LevelId(address.member(), address.row(), address.field()));
          outside = LevelValidation.refusal(next, check.reach());
          unchecked =
              check.hasProvider()
                  && (check.reach() == null
                      || check.reach() instanceof Contributions.UncheckedLevel);
        }
        if (outside != null) {
          if (input != null
              && input.getClientProperty("studio.numberField") instanceof NumberField number)
            number.setInvalidMessage(outside);
          ValueControl.refused(input);
          error(at, outside);
          return;
        }
      }
      if (staging()) setup.invalid.remove(name);
      submittingInput = input;
      submittingAddress = at;
      try {
        commit.accept(next, unchecked);
      } finally {
        submittingInput = null;
        submittingAddress = null;
      }
      if (staging()) updateSetupActions();
    };
  }

  private JComponent choiceControl(
      Member member,
      String name,
      MemberPresentation presentation,
      MemberValue written,
      List<String> words,
      ShapeId address,
      boolean enabled,
      BiConsumer<javax.swing.JTextField, MemberValue> save) {
    var effective =
        Optional.ofNullable(written)
            .or(presentation::inheritedValue)
            .or(() ->
                address == null || address.field() == null ? siteDefault(member) : Optional.empty())
            .or(presentation::defaultValue)
            .orElse(null);
    String selected = effective instanceof MemberValue.TextValue text ? text.text() : null;
    var choices = new ArrayList<>(words);
    if (selected != null && !choices.contains(selected)) choices.add(selected);
    var metrics = getFontMetrics(StudioTheme.font("ui-body"));
    int width =
        choices.stream().map(presentation::choiceLabel).mapToInt(metrics::stringWidth).sum()
            + choices.size() * StudioTheme.px("space-16");
    boolean shortChoices =
        choices.size() >= 2
            && choices.size() <= 3
            && width <= StudioTheme.px("inspector-label-max-width");
    return shortChoices
        ? segmentedChoice(name, presentation, choices, selected, enabled, save)
        : describedChoice(name, presentation, choices, selected, enabled, save);
  }

  private JComponent segmentedChoice(
      String name,
      MemberPresentation presentation,
      List<String> choices,
      String selected,
      boolean enabled,
      BiConsumer<javax.swing.JTextField, MemberValue> save) {
    var options =
        choices.stream()
            .map(word ->
                new SegmentedChoice.Option<>(
                    word,
                    presentation.choiceLabel(word),
                    presentation
                        .choice(word)
                        .flatMap(MemberPresentation.Choice::description)
                        .orElse("")))
            .toList();
    var choice =
        new SegmentedChoice<>(
            presentation.label(), options, selected == null ? choices.getFirst() : selected);
    choice.setName(name);
    if (selected == null) choice.setUnset();
    if (!canEditValues() || !enabled)
      choice.setDisabledReason(readOnly == null ? "This setting cannot be edited now." : readOnly);
    choice.onCommit(value -> submitChoice(choice, value, save));
    return choice;
  }

  private JComponent describedChoice(
      String name,
      MemberPresentation presentation,
      List<String> choices,
      String selected,
      boolean enabled,
      BiConsumer<javax.swing.JTextField, MemberValue> save) {
    var options =
        choices.stream()
            .map(word ->
                new DescribedMenu.Option<>(
                    word,
                    presentation.choiceLabel(word),
                    presentation
                        .choice(word)
                        .flatMap(MemberPresentation.Choice::description)
                        .orElse("")))
            .toList();
    var choice =
        new DescribedMenu<>(
            presentation.label(), options, selected == null ? choices.getFirst() : selected);
    choice.setName(name);
    choice.combo().setName(name);
    if (selected == null) choice.setUnset();
    if (!canEditValues() || !enabled)
      choice.setDisabledReason(readOnly == null ? "This setting cannot be edited now." : readOnly);
    choice.onCommit(value -> submitChoice(choice, value, save));
    return choice;
  }

  private void submitChoice(
      JComponent choice, String value, BiConsumer<javax.swing.JTextField, MemberValue> save) {
    submittingKit = choice;
    try {
      save.accept(null, new MemberValue.TextValue(value));
    } finally {
      submittingKit = null;
    }
  }

  private static JComponent focusControl(JComponent field) {
    if (field instanceof NumberField number) return number.input();
    if (field instanceof DescribedMenu<?> menu) return menu.combo();
    if (field instanceof SegmentedChoice<?> choice) return choice.focusTarget();
    if (field instanceof ReferenceList references) return references.focusTarget();
    if (field instanceof PicturePicker picker) return picker.focusTarget();
    return field;
  }

  private static void pendingKit(JComponent field, boolean pending) {
    if (field instanceof SegmentedChoice<?> choice) choice.setPending(pending);
    else if (field instanceof DescribedMenu<?> menu) menu.setPending(pending);
    else if (field instanceof ReferenceList references) references.setPending(pending);
    else if (field instanceof PicturePicker picker) picker.setPending(pending);
  }

  private static String pickPrompt(MemberPresentation presentation) {
    String kind =
        presentation.singular().filter(value -> !value.isBlank()).orElse("element").strip();
    String noun = kind.toLowerCase(java.util.Locale.ROOT);
    boolean vowel = "aeiou".indexOf(noun.charAt(0)) >= 0;
    return "Pick " + (vowel ? "an " : "a ") + noun + ".";
  }

  /// Tiles for an element setting an extension says it pictures, or null. The tiles offer the same
  /// elements the list would, so switching control never changes what can be picked; an element
  /// without a picture shows its name only.
  private PicturePicker pictureControl(
      Member member,
      String name,
      MemberPresentation presentation,
      MemberValue written,
      boolean enabled,
      BiConsumer<javax.swing.JTextField, MemberValue> save) {
    var source = pictures.forSetting(member.name()).orElse(null);
    if (source == null || elements.isEmpty()) return null;
    var effective = Optional.ofNullable(written).or(presentation::inheritedValue).orElse(null);
    String current =
        effective instanceof MemberValue.TextValue text && !text.text().isEmpty()
            ? text.text()
            : null;
    var choices = new ArrayList<PicturePicker.Choice>();
    for (var element : elements)
      choices.add(new PicturePicker.Choice(element, element, source.apply(element)));
    // A written name the site has no element for stays picked and marked, as the list shows it.
    if (current != null && !elements.contains(current))
      choices.add(new PicturePicker.Choice(current, current, Optional.empty(), true));
    var picker = new PicturePicker(presentation.label(), choices, current);
    picker.setName(name);
    if (!canEditValues() || !enabled)
      picker.setDisabledReason(readOnly == null ? "This setting cannot be edited now." : readOnly);
    int stamp = revision;
    picker.onCommit(value -> {
      if (stamp != revision) return;
      inputChanged(member, picker);
      submitChoice(picker, value, save);
    });
    return picker;
  }

  private ReferenceList referenceControl(
      Member member,
      String name,
      MemberPresentation presentation,
      MemberValue written,
      boolean optional,
      ShapeId address,
      boolean enabled,
      Consumer<MemberValue> commit) {
    var references = new ReferenceList(presentation.label());
    references.setName(name);
    references.setPickPrompt(pickPrompt(presentation));
    references.setCandidates(elements.stream().map(this::reference).toList());
    var effective = Optional.ofNullable(written).or(presentation::inheritedValue).orElse(null);
    var names =
        effective instanceof MemberValue.ElementsValue list
            ? list.names()
            : effective instanceof MemberValue.TextValue text && !text.text().isEmpty()
                ? List.of(text.text())
                : List.<String>of();
    references.setReferences(names.stream().map(this::reference).toList());
    if (!canEditValues() || !enabled)
      references.setDisabledReason(
          readOnly == null ? "This setting cannot be edited now." : readOnly);
    references.setPickDisabledReason(pickReference == null ? "The view is unavailable." : null);
    int stamp = revision;
    references.onCommit(values -> {
      if (stamp != revision) return;
      inputChanged(member, references);
      var nextNames = values.stream().map(ReferenceList.Reference::name).toList();
      MemberValue next =
          written instanceof MemberValue.ElementsValue
              ? new MemberValue.ElementsValue(nextNames)
              : nextNames.isEmpty()
                  ? optional ? null : new MemberValue.TextValue("")
                  : new MemberValue.TextValue(nextNames.getLast());
      var shown =
          written instanceof MemberValue.ElementsValue || values.isEmpty()
              ? values
              : List.of(values.getLast());
      references.putClientProperty(
          "studio.acceptReference", (Runnable) () -> references.setReferences(shown));
      submittingKit = references;
      submittingAddress = address;
      try {
        commit.accept(next);
        if (staging()) references.setReferences(shown);
      } finally {
        submittingKit = null;
        submittingAddress = null;
      }
    });
    references.onPick(active -> setReferencePicking(references, active));
    trackTree(
        references,
        member,
        address.row(),
        shapeOf(member, address.row()),
        presentation.help(),
        null);
    trackReference(references, references);
    return references;
  }

  private void setReferencePicking(ReferenceList references, boolean active) {
    if (!active) {
      if (referencePick != null) referencePick.close();
      referencePick = null;
    } else if (pickReference != null) {
      referencePick =
          pickReference.apply(
              picked -> {
                if (!disposed) references.acceptPicked(reference(picked));
              },
              () -> {
                if (!disposed) references.setPicking(false);
              });
    }
  }

  private ReferenceList.Reference reference(String name) {
    var detail = referenceDetails.get(name);
    return detail != null
        ? detail
        : new ReferenceList.Reference(name, "", "", !elements.contains(name));
  }

  private void trackReference(Component component, ReferenceList references) {
    component.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            activeReference = references;
          }
        });
    component.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            activeReference = references;
          }
        });
    if (component instanceof Container container)
      for (var child : container.getComponents()) trackReference(child, references);
  }

  private JComponent numberControl(
      Member member,
      String name,
      MemberPresentation presentation,
      MemberType type,
      MemberValue written,
      boolean optional,
      ShapeId address,
      boolean enabled,
      BiConsumer<javax.swing.JTextField, MemberValue> save,
      Consumer<String> refuse) {
    var effective =
        Optional.ofNullable(written)
            .or(presentation::inheritedValue)
            .or(() ->
                address == null || address.field() == null ? siteDefault(member) : Optional.empty())
            .or(presentation::defaultValue)
            .orElse(null);
    var number =
        type == MemberType.INTEGER
            ? new NumberField(
                presentation.label(),
                effective instanceof MemberValue.IntegerValue value ? value.value() : 0,
                presentation.unit().orElse(""))
            : NumberField.ratio(
                presentation.label(),
                effective instanceof MemberValue.NumberValue value ? value.spelling() : "0",
                presentation.unit().orElse(""));
    var input = number.input();
    input.setName(name);
    input.putClientProperty("studio.numberField", number);
    if (effective == null) number.setUnset();
    if (!canEditValues() || !enabled)
      number.setDisabledReason(readOnly == null ? "This setting cannot be edited now." : readOnly);
    applyDeclaredNumberRange(number, presentation, type);
    trackReachableNumberRange(number, presentation, type, address);
    configureNumberSubmission(
        number, input, member, name, presentation, address, optional, save, refuse);
    return number;
  }

  private void applyDeclaredNumberRange(
      NumberField number, MemberPresentation presentation, MemberType type) {
    if (presentation.minimum().isPresent() && presentation.maximum().isPresent()) {
      if (type == MemberType.INTEGER)
        number.setRange(
            ((MemberValue.IntegerValue) presentation.minimum().get()).value(),
            ((MemberValue.IntegerValue) presentation.maximum().get()).value());
      else
        number.setRatioRange(
            ((MemberValue.NumberValue) presentation.minimum().get()).spelling(),
            ((MemberValue.NumberValue) presentation.maximum().get()).spelling());
    }
  }

  private void trackReachableNumberRange(
      NumberField number, MemberPresentation presentation, MemberType type, ShapeId address) {
    if (type == MemberType.INTEGER
        && address != null
        && presentation.coordinate().filter("y"::equals).isPresent()) {
      Runnable reach =
          () -> {
            long low = Long.MIN_VALUE;
            long high = Long.MAX_VALUE;
            boolean hasLow = false;
            boolean hasHigh = false;
            if (siteBounds != null) {
              low = siteBounds.min().y();
              high = siteBounds.max().y();
              hasLow = true;
              hasHigh = true;
            }
            if (presentation.minimum().orElse(null) instanceof MemberValue.IntegerValue min) {
              low = Math.max(low, min.value());
              hasLow = true;
            }
            if (presentation.maximum().orElse(null) instanceof MemberValue.IntegerValue max) {
              high = Math.min(high, max.value());
              hasHigh = true;
            }
            if (drawing != null && !staging()) {
              var check =
                  drawing.reachableLevels(
                      new LevelId(address.member(), address.row(), address.field()));
              if (check.reach() instanceof Contributions.LevelRange range) {
                low = Math.max(low, range.lowest());
                high = Math.min(high, range.highest());
                hasLow = true;
                hasHigh = true;
              }
            }
            if (hasLow && hasHigh && low <= high) number.setRange(low, high);
            else number.clearRange();
          };
      reach.run();
      drawGates.add(reach);
    }
  }

  private void configureNumberSubmission(
      NumberField number,
      javax.swing.JTextField input,
      Member member,
      String name,
      MemberPresentation presentation,
      ShapeId address,
      boolean optional,
      BiConsumer<javax.swing.JTextField, MemberValue> save,
      Consumer<String> refuse) {
    Consumer<MemberValue> submit =
        next -> {
          if (next != null
              && ValueControl.outsideLimits(
                  next,
                  presentation,
                  reason -> {
                    number.setInvalidMessage(reason);
                    refuse.accept(reason);
                  })) return;
          save.accept(input, next);
        };
    number.onCommit(value -> submit.accept(new MemberValue.IntegerValue(value)));
    number.onRatioCommit(value -> submit.accept(new MemberValue.NumberValue(value)));
    if (optional) number.onEmpty(() -> submit.accept(null));
    number.addPropertyChangeListener(
        "kit.restore",
        event -> error(address == null ? new ShapeId(member.name(), -1, null) : address, null));
    if (staging()) {
      number.addPropertyChangeListener(
          "kit.invalidMessage",
          event -> {
            if (number.invalidMessage() != null) setup.invalid.add(name);
            else setup.invalid.remove(name);
            updateSetupActions();
          });
      number.onEdit(number::commit);
    }
  }

  private JComponent control(
      Member m,
      String name,
      MemberPresentation p,
      MemberType type,
      MemberValue value,
      boolean optional,
      List<String> words,
      Consumer<MemberValue> commit,
      int index) {
    var field =
        control(
            m,
            name,
            p,
            type,
            value,
            optional,
            words,
            (next, ignored) -> commit.accept(next),
            index < 0 ? null : new ShapeId(m.name(), index, null),
            true);
    track(field, m, index, shapeOf(m, index), p.help());
    return field;
  }

  private JComponent recordField(
      Member m,
      int index,
      Member.Field field,
      MemberValue value,
      String inactive,
      FormLine.Grid grid) {
    var fp = p(m).field(field.name());
    var address = new ShapeId(m.name(), index, field.name());
    var title = Ui.small(Html.literal(fp.label()), "text-secondary");
    var control =
        control(
            m,
            "field-" + m.name() + "-" + index + "-" + field.name(),
            fp,
            field.type(),
            value,
            !field.required(),
            field.type() == MemberType.ELEMENT ? elements : field.words(),
            (next, unchecked) -> saveRecordField(m, index, field.name(), next, unchecked),
            address,
            inactive == null);
    var target = focusControl(control);
    addressTargets.put(address, target);
    target.putClientProperty("address", address);
    configureText(control, m, address, fp, field.type());
    track(target, m, index, shapeOf(m, index), fp.help());
    var inheritance = inherited(fp, value);
    if (inheritance.isPresent() && !(control instanceof NumberField))
      showPlaceholder(control, fp, field.type(), fp.inheritedValue().orElseThrow(), true);
    title.setLabelFor(control);
    title.putClientProperty("address", address);
    track(title, m, index, shapeOf(m, index), fp.help());
    var parts = new ArrayList<Component>(List.of(title, control));
    if (!(control instanceof NumberField))
      fp.unit().ifPresent(u -> parts.add(Ui.small(Html.literal(u), "text-secondary")));
    if (fp.inherits().isPresent())
      parts.add(valueSource(control, fp, field.type(), value, address));
    else if (canEditValues() && value != null && !field.required())
      parts.add(removeField(address, fp));
    var line = new FormRow(Html.literal(fp.label()), control);
    if (parts.size() > 2)
      line.setMeta(
          Ui.row(
              StudioTheme.px("space-4"), parts.subList(2, parts.size()).toArray(Component[]::new)));
    track(line.label(), m, index, shapeOf(m, index), fp.help());
    if (inactive != null) return Ui.column(0, line, settingNote(inactive));
    return line;
  }

  /// A record field's line, then what concerns that field alone: its level note and its refusal.
  private void fieldRows(
      Consumer<JComponent> add,
      Member m,
      int index,
      Member.Field field,
      MemberValue value,
      String inactive,
      FormLine.Grid grid,
      boolean includeDescription) {
    var address = new ShapeId(m.name(), index, field.name());
    var line = indented(recordField(m, index, field, value, inactive, grid));
    line.setAlignmentX(Component.LEFT_ALIGNMENT);
    add.accept(line);
    add.accept(refusalRow(address, true));
    var unchecked = uncheckedNote(address, p(m).field(field.name()), value, true);
    if (unchecked != null) add.accept(unchecked);
    if (includeDescription) fieldDescription(add, p(m).field(field.name()));
  }

  private void fieldDescription(Consumer<JComponent> add, MemberPresentation presentation) {
    presentation
        .description()
        .filter(description -> !description.isBlank())
        .ifPresent(description -> {
          var note = settingNote(description);
          note.setBorder(Ui.pad(0, StudioTheme.px("space-24"), 0, 0));
          add.accept(note);
        });
  }

  /// Shows why a level cannot be checked or reached; a checked range belongs in the field meta.
  private JComponent uncheckedNote(
      ShapeId address, MemberPresentation p, MemberValue value, boolean indent) {
    if (value == null
        || drawing == null
        || staging()
        || p.coordinate().filter("y"::equals).isEmpty()) return null;
    var unchecked = Prose.small("", "text-secondary");
    unchecked.setFocusable(false);
    unchecked.setName("unchecked-" + suffix(address));
    var none = Prose.small("", "danger-text");
    none.setFocusable(false);
    none.setName("no-level-" + suffix(address));
    var holder = new StudioPanel(new BorderLayout());
    holder.setOpaque(false);
    holder.add(unchecked, BorderLayout.NORTH);
    holder.add(none, BorderLayout.SOUTH);
    if (indent) holder.setBorder(Ui.pad(0, StudioTheme.px("space-24"), 0, 0));
    holder.setAlignmentX(Component.LEFT_ALIGNMENT);
    var id = new LevelId(address.member(), address.row(), address.field());
    Runnable refresh =
        () -> {
          var check = drawing.reachableLevels(id);
          String reason =
              check.reach() instanceof Contributions.UncheckedLevel unverified
                  ? unverified.reason()
                  : check.hasProvider() && check.reach() == null ? LevelValidation.UNCHECKED : "";
          String noLevel =
              check.reach() instanceof Contributions.NoLevel
                  ? LevelValidation.text(check.reach())
                  : "";
          unchecked.setText(reason);
          unchecked.getAccessibleContext().setAccessibleName(reason);
          unchecked.setVisible(!reason.isEmpty());
          none.setText(noLevel);
          none.getAccessibleContext().setAccessibleName(noLevel);
          none.setVisible(!noLevel.isEmpty());
          holder.setVisible(!reason.isEmpty() || !noLevel.isEmpty());
        };
    refresh.run();
    drawGates.add(refresh);
    return holder;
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
    icon.setVerticalAlignment(javax.swing.SwingConstants.TOP);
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
    reset.addActionListener(e -> runAddressAction(address, "inspector.removeField"));
    bind(reset, "DELETE", "inspector.removeField", () -> reset.doClick(0));
    return reset;
  }

  private void configureText(
      JComponent component, Member member, ShapeId address, MemberPresentation p, MemberType type) {
    if (component instanceof NumberField number) component = number.input();
    if (!(component instanceof javax.swing.JTextField field) || staging()) return;
    ValueControl.designUndo(
        field,
        () -> {
          var written = valueAt(member, address);
          return written == null ? "" : written.toJson().toString();
        },
        actions);
    if (p.coordinate().filter("y"::equals).isEmpty()) return;
    ValueControl.listenText(
        field,
        () -> {
          MemberValue observed;
          try {
            observed =
                type == MemberType.INTEGER
                    ? new MemberValue.IntegerValue(Long.parseLong(field.getText()))
                    : new MemberValue.NumberValue(field.getText());
          } catch (IllegalArgumentException incomplete) {
            return;
          }
          error(address, levelError(address, observed));
        });
  }

  private String levelError(ShapeId address, MemberValue value) {
    var outside = ShapeNumbers.outsideY(value, siteBounds);
    if (outside != null || address == null || drawing == null || staging()) return outside;
    var id = new LevelId(address.member(), address.row(), address.field());
    return LevelValidation.refusal(value, drawing.reachableLevels(id).reach());
  }

  private void saveRecordField(Member m, int index, String field, MemberValue next) {
    saveRecordField(m, index, field, next, false);
  }

  private void saveRecordField(
      Member m, int index, String field, MemberValue next, boolean unchecked) {
    var records = (MemberValue.RecordsValue) value(m);
    var rows = new ArrayList<>(records.rows());
    var record = new LinkedHashMap<>(rows.get(index));
    if (next == null) record.remove(field);
    else record.put(field, next);
    rows.set(index, record);
    change(
        m,
        new MemberValue.RecordsValue(rows),
        shapeOf(m, index) != null
            || m.fields().stream().anyMatch(f -> p(m).field(f.name()).appliesWhen().isPresent())
            || p(m).field(field).inherits().isPresent()
            || next instanceof MemberValue.BoxValue
            || next instanceof MemberValue.PositionsValue,
        unchecked);
  }

  private JPanel recordHeader(Member m, int index) {
    var name = Ui.small(Html.literal(p(m).rowName(index)), "text-primary");
    track(name, m, index, null, p(m).help());
    return canEditValues() ? line(name, remove(m, index)) : line(name);
  }

  private JPanel listHeading(Member m) {
    var parts = new ArrayList<Component>();
    var title = Ui.small(Html.literal(p(m).label()), "text-secondary");
    track(title, m, -1, null, p(m).help());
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
    button.addActionListener(e -> {
      activate(m, -1, null);
      actions.accept(draw ? "inspector.addShape" : "inspector.addRow");
    });
    if (draw) drawGates.add(() -> gate(button, drawing.addReason(m.name()), label));
    focusTargets.putIfAbsent(m.name(), button);
    track(button, m, -1, null, p(m).help());
    return button;
  }

  private static boolean draws(Member m) {
    return m.type() == MemberType.BOX
        || m.type() == MemberType.POSITIONS
        || m.fields().stream()
            .anyMatch(f -> f.type() == MemberType.BOX || f.type() == MemberType.POSITIONS);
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
    if (index < 0 && m != draft) {
      String result = removalResult(m);
      button.setToolTipText(result);
      button.getAccessibleContext().setAccessibleDescription(result);
    }
    button.setFocusable(true);
    button.setName("remove-" + m.name() + "-" + index);
    button.addActionListener(e -> {
      activate(m, index, shapeOf(m, index));
      actions.accept(id);
    });
    track(button, m, index, shapeOf(m, index), p(m).help());
    bind(button, "DELETE", id, () -> button.doClick(0));
    return button;
  }

  private String resetLabel(Member member) {
    if (member == draft) return "Cancel";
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
    return "Remove " + p(member).singularLabel().toLowerCase(java.util.Locale.ROOT);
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
    boolean footprint = footprint(m, id);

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
    if (remove != null) header.add(remove, BorderLayout.LINE_END);
    header.setName("shape-actions-" + id.member() + "-" + id.row());
    var row =
        new StudioPanel() {
          @Override
          public java.awt.Dimension getMaximumSize() {
            return new java.awt.Dimension(Integer.MAX_VALUE, getPreferredSize().height);
          }

          @Override
          protected void paintBorder(java.awt.Graphics g) {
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
    row.setLayout(new javax.swing.BoxLayout(row, javax.swing.BoxLayout.Y_AXIS));
    // The ring is drawn inside the row, so its last line (often a refusal) keeps clear of it.
    row.setBorder(Ui.pad(0, 0, StudioTheme.px("stroke-focus") + StudioTheme.px("space-2"), 0));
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
    int stamp = revision;
    var editor = shapeEditor(m, id, name, geometry, footprint, stamp);
    editor.setAlignmentX(Component.LEFT_ALIGNMENT);
    trackInput(editor, m);
    row.add(editor);
    row.add(refusalRow(id, true));
    trackTree(row, m, id.row(), id, p(m).help(), null);
    addShapeRecordFields(row, m, id, record);
    shapeRows.put(id, row);
    addressTargets.put(id, row);
    return row;
  }

  private void addShapeRecordFields(
      JPanel row, Member member, ShapeId shape, Map<String, MemberValue> record) {
    if (shape.row() < 0) return;
    var recordGrid = new FormLine.Grid();
    for (var field : member.fields()) {
      var inactive = unusedWhen(member, field, record);
      if (inactive != null && !record.containsKey(field.name())) continue;
      if (field.type() == MemberType.BOX
          || field.type() == MemberType.POSITIONS
          || (!canEditValues()
              && !record.containsKey(field.name())
              && inherited(p(member).field(field.name()), null).isEmpty())) continue;
      fieldRows(
          row::add,
          member,
          shape.row(),
          field,
          record.get(field.name()),
          inactive,
          recordGrid,
          false);
    }
  }

  private JComponent shapeEditor(
      Member member, ShapeId id, String name, MemberValue geometry, boolean footprint, int stamp) {
    if (geometry instanceof MemberValue.BoxValue box) {
      var lo = box.span().min();
      var hi = box.span().max();
      var editor =
          new BoxField(
              name,
              new BoxField.Point(lo.x(), lo.y(), lo.z()),
              new BoxField.Point(hi.x(), hi.y(), hi.z()));
      configureCoordinates(editor.minimum(), name + " Min", footprint);
      configureCoordinates(editor.maximum(), name + " Max", footprint);
      editor.onCommit((min, max) -> {
        var low = new org.assemblyengine.studio.serve.Point(min.x(), min.y(), min.z());
        var high = new org.assemblyengine.studio.serve.Point(max.x(), max.y(), max.z());
        var changed = !low.equals(lo) ? editor.minimum() : editor.maximum();
        var old = !low.equals(lo) ? lo : hi;
        var next = !low.equals(lo) ? low : high;
        int axis = old.x() != next.x() ? 0 : old.y() != next.y() ? 1 : 2;
        submitShape(
            member,
            id,
            stamp,
            changed.axis(axis).input(),
            new MemberValue.BoxValue(new Span(low, high)));
      });
      return editor;
    }
    var points = ((MemberValue.PositionsValue) geometry).points();
    var rows = new ArrayList<Component>();
    for (int i = 0; i < points.size(); i++) {
      int index = i;
      var point = points.get(i);
      String title = name + " Point " + (i + 1);
      var editor = new CoordinateField(title, point.x(), point.y(), point.z());
      configureCoordinates(editor, title, footprint);
      editor.onCommit((axis, value) -> {
        var next = new ArrayList<>(points);
        next.set(
            index,
            new org.assemblyengine.studio.serve.Point(
                axis == 0 ? value : point.x(),
                axis == 1 ? value : point.y(),
                axis == 2 ? value : point.z()));
        submitShape(
            member, id, stamp, editor.axis(axis).input(), new MemberValue.PositionsValue(next));
      });
      var line = new FormRow("Point " + (i + 1), editor);
      if (canEditValues() && id.row() < 0) {
        var remove = Buttons.quiet(Icons.get("close"), "Remove point", Buttons.Height.COMPACT);
        remove.addActionListener(e -> {
          activate(member, index, id);
          actions.accept("inspector.removeRow");
        });
        line.setMeta(remove);
      }
      rows.add(line);
    }
    return Ui.column(StudioTheme.px("space-4"), rows.toArray(Component[]::new));
  }

  private void configureCoordinates(CoordinateField coordinates, String title, boolean footprint) {
    for (int axis = 0; axis < 3; axis++) {
      int index = axis;
      NumberField number = coordinates.axis(axis);
      var input = number.input();
      input.putClientProperty("studio.numberField", number);
      input.setName(title + " " + "XYZ".charAt(axis));
      String written = input.getText();
      ValueControl.designUndo(input, () -> written, actions);
      if (footprint && axis == 1) coordinates.setAxisVisible(axis, false);
      if (!canEditValues())
        number.setDisabledReason(readOnly == null ? "Finish site settings first." : readOnly);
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
      bounds.run();
      drawGates.add(bounds);
    }
  }

  private void submitShape(
      Member member, ShapeId id, int stamp, javax.swing.JTextField field, MemberValue next) {
    if (stamp != revision) return;
    submittingInput = field;
    submittingAddress = id;
    try {
      if (id.row() < 0) change(member, next, true);
      else saveRecordField(member, id.row(), id.field(), next);
    } finally {
      submittingInput = null;
      submittingAddress = null;
    }
  }

  private record RowLevel(
      ShapeId address, MemberType type, MemberPresentation presentation, MemberValue value) {
    LevelId id() {
      return new LevelId(address.member(), address.row(), address.field());
    }
  }

  private Map<String, MemberValue> record(Member member, int row) {
    if (row >= 0
        && value(member) instanceof MemberValue.RecordsValue records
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
        var level = levelAt(new ShapeId(member.name(), shape.row(), field.name()));
        if (level != null) return level;
      }
    }
    for (var candidate : members) {
      var level = levelAt(new ShapeId(candidate.name(), -1, null));
      if (level != null) return level;
    }
    return null;
  }

  private RowLevel levelAt(ShapeId id) {
    if (id == null) return null;
    var member = member(id);
    if (member == null || !applies(member)) return null;
    if (id.field() == null && id.row() < 0)
      return level(id, member.type(), p(member), value(member));
    for (var field : member.fields()) {
      if (!field.name().equals(id.field())) continue;
      var row = record(member, id.row());
      if (unusedWhen(member, field, row) != null) return null;
      return level(id, field.type(), p(member).field(field.name()), row.get(field.name()));
    }
    return null;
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

  private static String suffix(ShapeId address) {
    return address.member() + "-" + address.row() + "-" + address.field();
  }

  private static void bind(JComponent owner, String key, String action, Runnable run) {
    bind(owner, javax.swing.KeyStroke.getKeyStroke(key), action, run);
  }

  private static void bind(
      JComponent owner, javax.swing.KeyStroke key, String action, Runnable run) {
    if (key == null) return;
    owner.getInputMap(WHEN_FOCUSED).put(key, action);
    owner.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(key, action);
    owner
        .getActionMap()
        .put(
            action,
            new AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                run.run();
              }
            });
  }

  private void refreshSelectionStrip() {
    if (mountSelection == null || initializing) return;
    displayedAddress = shapes.current().orElse(null);
    if (displayedAddress == null) {
      mountSelection.accept(
          Ui.small("Select a shape in the view or in the list", "text-secondary"));
      return;
    }
    // The Inspector header names the element; shape commands stay in the palette and preview keys.
    mountSelection.accept(null);
  }

  private boolean footprint(Member m, ShapeId id) {
    return (id.field() == null ? p(m) : p(m).field(id.field())).footprint();
  }

  private static void gate(JButton button, String reason, String label) {
    button.setEnabled(reason == null);
    button.setToolTipText(reason == null ? label : reason);
  }

  private void touch() {
    lastInteraction = System.nanoTime();
  }

  private void activate(Member m, int index, ShapeId id) {
    target(m, index, id);
    var address = id == null ? new ShapeId(m.name(), index, null) : id;
    select(address, geometryAt(address) != null || levelAt(address) != null);
  }

  private ShapeId componentAddress(Component component, Member member, int row, ShapeId shape) {
    if (component instanceof JComponent c) {
      if (c.getClientProperty("address") instanceof ShapeId id) return id;
      if (c.getClientProperty("level") instanceof LevelId id)
        return new ShapeId(id.member(), id.row(), id.field());
    }
    return shape == null ? new ShapeId(member.name(), row, null) : shape;
  }

  private void target(Member m, int index, ShapeId id) {
    touch();
    activeReference = null;
    active = m;
    activeRow = index;
    activeShape = id;
    activeLevel = null;
  }

  private void trackTree(
      Component c, Member m, int index, ShapeId id, String hint, JButton disclosure) {
    if (c == disclosure) return;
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
      for (var child : container.getComponents()) trackTree(child, m, index, id, hint, disclosure);
  }

  private void track(Component c, Member m, int index, ShapeId id, String hint) {
    if (hint != null && !hint.isBlank()) helpTexts.add(hint);
    c.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent e) {
            focusedShape = id;
            highlight();
            // Regaining focus is not navigation: the user may be working on a stop that made
            // a different row current while this field still held keyboard focus.
            boolean restored = givenFocus == c;
            givenFocus = null;
            boolean returned =
                e.isTemporary()
                    || switch (e.getCause()) {
                      case ACTIVATION, ROLLBACK, UNEXPECTED -> true;
                      default -> false;
                    };
            if (!restored && !returned) selectAddress(componentAddress(c, m, index, id));
            shapes.hover(id, MemberForm.this);
            showHelp.accept(hint);
          }

          @Override
          public void focusLost(FocusEvent e) {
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
            showHelp.accept(hint);
            if (id != null) shapes.hover(id, MemberForm.this);
          }

          @Override
          public void mouseExited(MouseEvent e) {
            if (id != null && shapes.hovered().filter(id::equals).isPresent())
              shapes.hover(null, MemberForm.this);
          }

          @Override
          public void mousePressed(MouseEvent e) {
            givenFocus = null;
            selectAddress(componentAddress(c, m, index, id));
            if (id != null && !c.isFocusable() && SwingUtilities.isLeftMouseButton(e)) {
              var row = shapeRows.get(id);
              if (row != null) requestFocus.accept(row);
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
    if (changed) {
      if (current == null) target(null, -1, null);
      else selectAddress(current);
    }
    if (current != null && (changed || source == ElementShapes.SelectionOrigin.CANVAS)) {
      var geometry = geometryAt(current);
      var row = geometry == null ? addressTargets.get(current) : shapeRows.get(geometry.id());
      if (row != null) {
        showShapeTab.run();
        revealAfterLayout(row, false);
      }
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
    if (m == null || !applies(m)) return null;
    boolean recordLevel = levelAt(address) != null;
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
    var member = member(id);
    if (member == null) return false;
    var geometry = geometryAt(id);
    target(member, id.row(), geometry == null ? id : geometry.id());
    var level = levelAt(id);
    if (level == null && geometry != null) level = rowLevel(member, geometry.id());
    activeLevel = level == null ? null : level.id();
    select(id, geometry != null || level != null);
    return true;
  }

  /// Reaching a whole setting or a whole list that is no shape (the shape choice, a slope, the
  /// heading of the pads) is not a change of place: the shape being worked on stays current, with
  /// its strip and grips. That includes the link that starts drawing a new row.
  private void select(ShapeId id, boolean place) {
    if (!place && id.row() < 0 && id.field() == null && shapes.currentShape().isPresent()) return;
    shapes.select(id, this);
  }

  public boolean runAddressAction(ShapeId address, String action) {
    if (picker != null) render();
    if (!selectAddress(address) || !canRunAction(action)) return false;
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

  private void trackInput(Component component, Member member) {
    if (component instanceof SegmentedChoice<?> choice) {
      choice.addPropertyChangeListener("kit.edit", event -> inputChanged(member, choice));
    } else if (component instanceof javax.swing.JTextField field) {
      ValueControl.listenText(field, () -> inputChanged(member, field));
    } else if (component instanceof javax.swing.JComboBox<?> choice) {
      choice.addItemListener(event -> {
        if (event.getStateChange() == java.awt.event.ItemEvent.SELECTED)
          inputChanged(member, choice);
      });
    } else if (component instanceof Container container) {
      for (var child : container.getComponents()) trackInput(child, member);
    }
  }

  private void inputChanged(Member member, Component field) {
    if (rendering && submittedInput != null && field == submittedInput.field) return;
    if (field == null || submittedInput == null || field != submittedInput.field)
      inputChanges.put(member.name(), ++inputVersion);
    inputChanged.run();
  }

  private void error(ShapeId address, String message) {
    var error = refusalFor(address);
    if (error != null) error.show(message);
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

  private ShapeId addressOf(Member m) {
    return submittingAddress != null && submittingAddress.member().equals(m.name())
        ? submittingAddress
        : new ShapeId(m.name(), -1, null);
  }

  private void change(Member m, MemberValue next, boolean structural) {
    change(m, next, structural, false);
  }

  private void change(Member m, MemberValue next, boolean structural, boolean unchecked) {
    if (disposed || rendering || !canEditValues()) return;
    var address = addressOf(m);
    if (staging()) {
      stageChange(m, next, structural, address);
      return;
    }
    if (pending) return;
    if (unchanged(m, next)) {
      clearError(address);
      return;
    }
    pending = true;
    changeAddress = address;
    var input = submittingInput == null ? null : new SubmittedInput(submittingInput);
    var number =
        submittingInput != null
                && submittingInput.getClientProperty("studio.numberField")
                    instanceof NumberField field
            ? field
            : null;
    if (number != null) number.setPending(true);
    var kit = submittingKit;
    pendingKit(kit, true);
    submittedInput = input;
    int version = inputChanges.getOrDefault(m.name(), 0);
    submit.change(
        m.name(),
        Optional.ofNullable(next),
        () ->
            !disposed
                && inputChanges.getOrDefault(m.name(), 0) == version
                && (input == null || input.field.getText().equals(input.text)),
        result ->
            finishChange(m, next, structural, unchecked, address, input, number, kit, result));
  }

  private boolean unchanged(Member member, MemberValue next) {
    return (next == null && draft == member)
        || (Objects.equals(value(member), next) && draft != member);
  }

  private void stageChange(Member m, MemberValue next, boolean structural, ShapeId address) {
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
      MemberValue next,
      boolean structural,
      boolean unchecked,
      ShapeId address,
      SubmittedInput input,
      NumberField number,
      JComponent kit,
      Submission result) {
    pending = false;
    var currentNumber =
        input != null
                && input.field.getClientProperty("studio.numberField") instanceof NumberField field
            ? field
            : number;
    if (currentNumber != null) currentNumber.setPending(false);
    pendingKit(kit, false);
    if (unchecked && result.applied()) uncheckedLevel.run();
    if (disposed) return;
    if (!result.applied()) {
      refuseChange(m, address, input, kit, currentNumber, result);
      return;
    }
    if (currentNumber != null) currentNumber.acceptInput();
    if (kit instanceof ReferenceList references
        && references.getClientProperty("studio.acceptReference") instanceof Runnable accept)
      accept.run();
    if (submittedInput == input) submittedInput = null;
    if (next == null) values.remove(m.name());
    else values.put(m.name(), next);
    if (draft == m) {
      draft = null;
      draftValue = null;
    }
    clearError(address);
    ValueControl.refreshDesignUndo(focusTargets.get(m.name()));
    if (structural) refreshAfterStructuralChange(m, next);
  }

  private void refuseChange(
      Member m,
      ShapeId address,
      SubmittedInput input,
      JComponent kit,
      NumberField currentNumber,
      Submission result) {
    if (result.inlineError() != null) {
      if (currentNumber != null) currentNumber.setInvalidMessage(result.inlineError());
      if (kit instanceof DescribedMenu<?> menu) menu.setInvalidMessage(result.inlineError());
      if (kit instanceof ReferenceList references)
        references.setInvalidMessage(result.inlineError());
      if (input != null) ValueControl.refused(input.field);
      error(address, result.inlineError());
      showHelp.accept(result.inlineError());
    }
    if (m.name().equals(selectOnFocus)) {
      selectOnFocus = null;
      requestedFocus = null;
    }
  }

  private void refreshAfterStructuralChange(Member m, MemberValue next) {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    String prior =
        focus == null || !SwingUtilities.isDescendingFrom(focus, this) ? null : focus.getName();
    if (localShapes) rebuildLocalShapes();
    render();
    JComponent field = prior == null ? null : named(this, prior);
    if (m.name().equals(requestedFocus)) field = focusTargets.get(requestedFocus);
    if (field == null && next == null) field = focusTargets.getOrDefault(m.name(), addSetting);
    if (field != null) focusAfterLayout(field);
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
    c.scrollRectToVisible(new Rectangle(0, 0, c.getWidth(), c.getHeight()));
    givenFocus = c;
    requestFocus.accept(c);
  }

  private void focusAfterLayout(JComponent c) {
    revealAfterLayout(c, true);
  }

  private void revealAfterLayout(JComponent c, boolean takeFocus) {
    if (c == null) return;
    SwingUtilities.invokeLater(() -> {
      if (disposed || !SwingUtilities.isDescendingFrom(c, this)) return;
      if (takeFocus) focus(c);
      else c.scrollRectToVisible(new Rectangle(c.getSize()));
      if (c.getWidth() == 0 || c.getHeight() == 0) {
        c.addComponentListener(
            new java.awt.event.ComponentAdapter() {
              @Override
              public void componentResized(java.awt.event.ComponentEvent event) {
                if (c.getWidth() == 0 || c.getHeight() == 0) return;
                c.removeComponentListener(this);
                if (!disposed && SwingUtilities.isDescendingFrom(c, MemberForm.this))
                  c.scrollRectToVisible(new Rectangle(0, 0, c.getWidth(), c.getHeight()));
              }
            });
      }
      if (takeFocus && c == focusTargets.get(requestedFocus)) {
        if (requestedFocus.equals(selectOnFocus) && c instanceof javax.swing.JTextField field) {
          field.selectAll();
        }
        selectOnFocus = null;
        requestedFocus = null;
      }
    });
  }

  private void showPicker() {
    if (inlineAdoption != null) {
      choose(inlineAdoption);
      return;
    }
    body.removeAll();
    if (headerAction != null) headerAction.accept(null);
    picker =
        new SettingPicker(
            members.stream().filter(this::canAddSetting).toList(),
            presentation,
            this::choose,
            () -> {
              render();
              if (addSetting != null) focus(addSetting);
            });
    body.add(Ui.column(0, picker), BorderLayout.NORTH);
    revalidate();
    repaint();
    focus(picker.search);
  }

  private void choose(Member m) {
    if (!applies(m)) return;
    activate(m, -1, null);
    if (!siteSettings() && value(m) == null && inherited(p(m), null).isPresent()) {
      requestedFocus = m.name();
      selectOnFocus = m.name();
      render();
      change(m, p(m).inheritedValue().orElseThrow(), true);
      return;
    }
    if (visible(m)) {
      render();
      var target = focusTargets.get(m.name());
      if (target != null) focusAfterLayout(target);
      return;
    }
    requestedFocus = m.name();
    if (drawing != null && draws(m) && p(m).defaultValue().isEmpty()) {
      render();
      String reason = drawing.addReason(m.name());
      if (reason == null) drawing.add(m.name());
      else showHelp.accept(reason);
      return;
    }
    var initial = p(m).initial(m.type(), m.words());
    draft = m;
    draftValue = initial;
    if (siteSettings() && scalar(m.type())) {
      draftValue = null;
      render();
      focusAfterLayout(focusTargets.get(m.name()));
      return;
    }
    if (initial instanceof MemberValue.TextValue v && v.text().isEmpty()) {
      render();
      focusAfterLayout(focusTargets.get(m.name()));
      return;
    }
    // A refused initial value stays editable, but the next engine reply still has authority.
    render();
    change(m, initial, true);
  }

  public boolean canRunAction(String id) {
    if (disposed || picker != null || pending) return false;
    if (readOnlyAction != null && id.equals(readOnlyAction.getActionCommand())) return true;
    if (id.equals(addSettingAction())) return addSetting != null;
    if (id.equals("inspector.saveRequiredSiteSettings")) return setupReady();
    if (id.equals("inspector.cancelRequiredSiteSettings")) return staging();
    var shape = actionShape();
    if (!canEditValues()) return false;
    return switch (id) {
      case "inspector.addReference",
          "inspector.removeReference",
          "inspector.pickReference",
          "inspector.cancelPick" ->
          activeReference != null && activeReference.canRunAction(id);
      case "inspector.resetToSite" ->
          active != null
              && (activeRow >= 0
                  ? removableField() != null
                  : !active.required() && value(active) != null);
      case "inspector.redraw",
          "inspector.changeHeight",
          "inspector.addPoint",
          "inspector.pickLevel",
          "inspector.editWithKeys" ->
          spatialRefusal(
                  id,
                  id.equals("inspector.pickLevel") && activeLevel != null
                      ? new ShapeId(activeLevel.member(), activeLevel.row(), activeLevel.field())
                      : shape)
              == null;
      case "inspector.removeField" -> removableField() != null;
      case "inspector.addShape" ->
          shape != null && missingGeometry(shape)
              ? drawing == null || drawing.pickReason(shape) == null
              : drawing != null
                  && active != null
                  && draws(active)
                  && drawing.addReason(active.name()) == null;
      case "inspector.cancelSettingDraft" -> active != null && active == draft;
      case "inspector.removeSiteSetting" ->
          siteSettings()
              && active != null
              && active != draft
              && !active.required()
              && value(active) != null;
      case "inspector.removeSetting" ->
          !siteSettings()
              && active != null
              && active != draft
              && !active.required()
              && value(active) != null
              && (!(value(active) instanceof MemberValue.RecordsValue
                      || value(active) instanceof MemberValue.ElementsValue)
                  || !applies(active)
                  || rowCount(active) == 0);
      case "inspector.removeRow" ->
          active != null && activeRow >= 0 && activeRow < rowCount(active);
      case "inspector.addRow" ->
          active != null
              && (drawing == null || !draws(active))
              && ((staging() && value(active) == null && !scalar(active.type()))
                  || active.type() == MemberType.RECORDS
                  || active.type() == MemberType.ELEMENTS
                  || active.type() == MemberType.POSITIONS);
      default -> false;
    };
  }

  public String actionName(String id) {
    if (inlineAdoption != null && id.equals("inspector.addSetting")) return "Adopt matching blocks";
    if (active == null) return null;
    return switch (id) {
      case "inspector.removeSetting", "inspector.removeSiteSetting" ->
          active == draft ? null : resetLabel(active);
      case "inspector.removeField" -> {
        var field = removableField();
        yield field == null ? null : settingVerb(p(active).field(field.name()), false);
      }
      case "inspector.removeRow" ->
          activeRow < 0
              ? null
              : active.type() == MemberType.POSITIONS ? "Remove point" : rowRemoveLabel(active);
      case "inspector.addRow" ->
          staging() && value(active) == null && !scalar(active.type())
              ? "Set " + lower(p(active).label())
              : listAddLabel(active);
      case "inspector.addShape" -> {
        var shape = actionShape();
        yield shape != null && missingGeometry(shape)
            ? "Add " + lower(p(active).field(shape.field()).label())
            : active.type() == MemberType.RECORDS
                ? listAddLabel(active)
                : "Add " + lower(p(active).label());
      }
      default -> null;
    };
  }

  private static String lower(String name) {
    return name.toLowerCase(java.util.Locale.ROOT);
  }

  private String listAddLabel(Member member) {
    return "Add "
        + (member.type() == MemberType.POSITIONS ? "points" : lower(p(member).singularLabel()));
  }

  private Member.Field removableField() {
    var address = shapes.current().orElse(null);
    if (address == null || address.field() == null || active == null) return null;
    if (!record(active, activeRow).containsKey(address.field())) return null;
    return active.fields().stream()
        .filter(f -> f.name().equals(address.field()) && !f.required())
        .findFirst()
        .orElse(null);
  }

  private String spatialRefusal(String action, ShapeId id) {
    if (disposed || pending || picker != null) return "Finish the current edit first.";
    if (!editable()) return readOnly;
    if (id == null) return "Select a shape in the view or in the list";
    if (action.equals("inspector.editWithKeys"))
      return gripFocusReason == null ? "The view has no editable grips." : gripFocusReason.get();
    if (drawing == null) return "The view is unavailable.";
    if (action.equals("inspector.pickLevel")) {
      var level = levelAt(id);
      return level == null ? "Select a level first." : drawing.pickLevelReason(level.id());
    }
    var geometry = geometryAt(id);
    if (geometry == null) return "Select a shape in the view or in the list";
    return switch (action) {
      case "inspector.redraw" -> drawing.pickReason(geometry.id());
      case "inspector.changeHeight" ->
          footprint(member(geometry.id()), geometry.id())
              ? "This box has no height to change."
              : drawing.changeHeightReason(geometry.id());
      case "inspector.addPoint" -> drawing.addPointReason(geometry.id());
      default -> throw new IllegalArgumentException(action);
    };
  }

  private int rowCount(Member m) {
    return switch (value(m)) {
      case null -> 0;
      case MemberValue.RecordsValue r -> r.rows().size();
      case MemberValue.ElementsValue r -> r.names().size();
      case MemberValue.PositionsValue r -> r.points().size();
      default -> 0;
    };
  }

  private ShapeId actionShape() {
    return activeShape != null
        ? activeShape
        : active == null ? shapes.current().orElse(null) : null;
  }

  private boolean missingGeometry(ShapeId id) {
    return active != null
        && active.name().equals(id.member())
        && id.row() >= 0
        && value(active) instanceof MemberValue.RecordsValue records
        && id.row() < records.rows().size()
        && !records.rows().get(id.row()).containsKey(id.field());
  }

  public void runAction(String id) {
    if (!canRunAction(id)) return;
    if (readOnlyAction != null && id.equals(readOnlyAction.getActionCommand())) {
      readOnlyAction.doClick(0);
      return;
    }
    var shape = actionShape();
    switch (id) {
      case "inspector.addReference",
          "inspector.removeReference",
          "inspector.pickReference",
          "inspector.cancelPick" ->
          activeReference.runAction(id);
      case "inspector.addSetting" -> showPicker();
      case "inspector.addSiteSetting" -> {
        if (needsSetup()) startSetup();
        else showPicker();
      }
      case "inspector.cancelRequiredSiteSettings" -> cancelSetup();
      case "inspector.saveRequiredSiteSettings" -> saveSetup();
      case "inspector.redraw" -> drawing.redraw(shape);
      case "inspector.changeHeight" -> drawing.changeHeight(shape);
      case "inspector.addPoint" -> drawing.addPoint(shape);
      case "inspector.pickLevel" -> drawing.pickLevel(activeLevel);
      case "inspector.editWithKeys" -> {} // WorkspaceView owns the focus change.
      case "inspector.removeField" ->
          saveRecordField(active, activeRow, removableField().name(), null);
      case "inspector.resetToSite" -> {
        if (activeRow >= 0) saveRecordField(active, activeRow, removableField().name(), null);
        else change(active, null, true);
      }
      case "inspector.addShape" -> {
        if (shape != null && missingGeometry(shape)) {
          if (drawing != null) drawing.redraw(shape);
          else {
            var f =
                active.fields().stream()
                    .filter(field -> field.name().equals(shape.field()))
                    .findFirst()
                    .orElseThrow();
            saveRecordField(
                active,
                shape.row(),
                shape.field(),
                p(active).field(shape.field()).initial(f.type(), f.words()));
          }
        } else drawing.add(active.name());
      }
      case "inspector.cancelSettingDraft" -> {
        var cancelled = draft;
        draft = null;
        draftValue = null;
        inputChanged(cancelled, null);
        render();
        if (addSetting != null) focus(addSetting);
      }
      case "inspector.removeSetting", "inspector.removeSiteSetting" -> change(active, null, true);
      case "inspector.removeRow" -> editList(false);
      case "inspector.addRow" -> editList(true);
      default -> throw new IllegalArgumentException(id);
    }
  }

  private void editList(boolean add) {
    var m = active;
    if (staging() && value(m) == null) {
      change(m, p(m).initial(m.type(), m.words()), true);
      return;
    }
    MemberValue next =
        switch (value(m)) {
          case MemberValue.RecordsValue v -> {
            var rows = new ArrayList<>(v.rows());
            if (add) rows.add(p(m).recordDefaults(m));
            else rows.remove(activeRow);
            yield new MemberValue.RecordsValue(rows);
          }
          case MemberValue.ElementsValue v -> {
            var names = new ArrayList<>(v.names());
            if (add) names.add(elements.isEmpty() ? "" : elements.getFirst());
            else names.remove(activeRow);
            yield new MemberValue.ElementsValue(names);
          }
          case MemberValue.PositionsValue v -> {
            var points = new ArrayList<>(v.points());
            if (add) points.add(new org.assemblyengine.studio.serve.Point(0, 0, 0));
            else points.remove(activeRow);
            yield new MemberValue.PositionsValue(points);
          }
          default -> throw new IllegalStateException("Not a list");
        };
    change(m, next, true);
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

  /// Engine replies replace the form, but not the builder's keyboard destination.
  public void restoreFrom(MemberForm previous) {
    if (editable() && needsSetup() && previous.staging()) {
      setup.open = true;
      for (var member : setup.required) {
        var staged = previous.values.get(member.name());
        if (staged != null) values.put(member.name(), staged);
      }
      setup.invalid.addAll(previous.setup.invalid);
      rebuildLocalShapes();
    }
    if (previous.active != null) {
      active =
          members.stream()
              .filter(m -> m.name().equals(previous.active.name()) && visible(m))
              .findFirst()
              .orElse(null);
      if (active != null) {
        activeRow = previous.activeRow;
        activeShape = previous.activeShape;
      }
    }
    String focusName = null;
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (owner != null && SwingUtilities.isDescendingFrom(owner, previous))
      focusName = owner.getName();
    render();
    if (previous.picker != null && addSetting != null) {
      showPicker();
      picker.search.setText(previous.picker.search.getText());
    } else {
      restoreFocus(previous, owner, focusName);
    }
  }

  private void restoreFocus(MemberForm previous, Component owner, String focusName) {
    JComponent target = focusName == null ? null : named(this, focusName);
    if (previous.requestedFocus != null) {
      requestedFocus = previous.requestedFocus;
      selectOnFocus = previous.selectOnFocus;
      if (selectOnFocus == null || values.containsKey(selectOnFocus))
        target = focusTargets.getOrDefault(requestedFocus, target);
    }
    if (target == null) return;
    restoreFocusedDraft(previous, owner, target);
    focusAfterLayout(target);
  }

  private void restoreFocusedDraft(MemberForm previous, Component owner, JComponent target) {
    if (owner instanceof javax.swing.JTextField from
        && target instanceof javax.swing.JTextField to
        && active != null
        && selectOnFocus == null
        && Objects.equals(value(active), previous.value(previous.active))) {
      to.setText(from.getText());
      for (var refused : previous.errors.entrySet()) {
        var shown = errors.get(refused.getKey());
        if (shown != null
            && refused.getKey().member().equals(active.name())
            && refused.getValue().row().isVisible())
          shown.show(refused.getValue().text().getText());
      }
    }
  }
}
