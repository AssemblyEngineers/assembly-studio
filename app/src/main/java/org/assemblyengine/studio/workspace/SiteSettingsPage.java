package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ElementInspector.OPEN_BLOCKING_FINDING;
import static org.assemblyengine.studio.workspace.ElementInspector.OPEN_SETTINGS_FILE;
import static org.assemblyengine.studio.workspace.ElementInspector.blockingFinding;
import static org.assemblyengine.studio.workspace.ElementInspector.detailsOf;
import static org.assemblyengine.studio.workspace.ElementInspector.findForm;
import static org.assemblyengine.studio.workspace.ElementInspector.loadProblem;
import static org.assemblyengine.studio.workspace.ElementInspector.locked;
import static org.assemblyengine.studio.workspace.ElementInspector.lockedReason;
import static org.assemblyengine.studio.workspace.ElementInspector.matchingAction;
import static org.assemblyengine.studio.workspace.ElementInspector.outdated;
import static org.assemblyengine.studio.workspace.ElementInspector.printMember;
import static org.assemblyengine.studio.workspace.ElementInspector.readOnlyReason;
import static org.assemblyengine.studio.workspace.ElementInspector.recoveryButton;
import static org.assemblyengine.studio.workspace.ElementInspector.referenceDetails;
import static org.assemblyengine.studio.workspace.ElementInspector.replace;

import java.awt.BorderLayout;
import java.awt.KeyboardFocusManager;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions.LevelSettings;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.Settings;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingsBlock;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingsGroup;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.ElementInspector.EditNotice;
import org.assemblyengine.studio.workspace.ElementInspector.EditSource;
import org.assemblyengine.studio.workspace.ElementInspector.ReadState;
import org.assemblyengine.studio.workspace.ElementInspector.RecoveryNavigation;

/// Owns the site's settings reply and its optional Swing presentation on the event thread.
/// Extensions can read the accepted reply before any settings controls have been built.
final class SiteSettingsPage extends StudioPanel {
  private final LanguageServer lsp;
  private final WorkspaceClient workspace;
  private final Consumer<String> actions;
  private final Consumer<Edit> edit;
  private final Runnable levelSettingsChanged;
  private final LevelSettingsBinding levels = new LevelSettingsBinding();
  private final JPanel content = new StudioPanel(new BorderLayout());
  private final EditNotice notice = new EditNotice();
  private final Map<GroupKey, GroupForm> forms = new LinkedHashMap<>();
  private final JLabel saving = Ui.small("", "text-secondary");
  private final JButton cancelSave = Buttons.link("Cancel", Buttons.Height.COMPACT);
  private final JPanel setupProgress = Ui.row(StudioTheme.px("space-6"), saving, cancelSave);
  private ReadState requested;
  private ReadState acceptedRead;
  private CompletableFuture<Settings> inFlight;
  private long requestNumber;
  private long acceptedRequest;
  private Reply accepted;
  private boolean loading;
  private DesignMessage loadFailure;
  private List<GroupKey> layoutGroups;
  private boolean selected;
  private boolean dirty = true;
  private boolean disposed;
  private BiFunction<Consumer<String>, Runnable, Registration> picker;
  private RecoveryNavigation navigation = RecoveryNavigation.NONE;
  private Address pending;
  private long revealAfter;

  private record Reply(Settings settings, EditSource source) {}

  record GroupKey(String component, String group) {
    GroupKey(SettingsGroup group) {
      this(group.component(), group.group());
    }
  }

  record Address(GroupKey group, String member) {}

  record Edit(
      Supplier<CompletableFuture<WorkspaceClient.PrintResult>> print,
      EditSource source,
      String readOnly,
      String historyName,
      String label,
      String success,
      BooleanSupplier inputCurrent,
      Consumer<EditSaveProgress> progress,
      Address address,
      Consumer<MemberForm.Submission> done) {}

  private record Access(
      String reason, Diagnostic finding, Consumer<Diagnostic> openFinding, Runnable openFile) {
    static final Access EDITABLE = new Access(null, null, null, null);

    Access(String reason) {
      this(reason, null, null, null);
    }

    JButton button() {
      if (openFinding != null && finding != null)
        return recoveryButton(
            OPEN_BLOCKING_FINDING, "Open finding", () -> openFinding.accept(finding));
      return openFile == null
          ? null
          : recoveryButton(OPEN_SETTINGS_FILE, "Open settings.ae", openFile);
    }
  }

  private static final MemberForm.References NO_REFERENCES = new MemberForm.References(List.of());

  SiteSettingsPage(
      LanguageServer lsp,
      WorkspaceClient workspace,
      Consumer<String> actions,
      Consumer<Edit> edit,
      Runnable levelSettingsChanged) {
    super(new BorderLayout());
    this.lsp = lsp;
    this.workspace = workspace;
    this.actions = actions;
    this.edit = edit;
    this.levelSettingsChanged = levelSettingsChanged;
    setOpaque(false);
    int inset = PaneContent.inset();
    notice.setBorder(Ui.pad(0, inset, 0, inset));
    add(notice, BorderLayout.NORTH);
    setupProgress.setBorder(Ui.pad(0, inset, 0, inset));
    setupProgress.setVisible(false);
    cancelSave.setActionCommand("design.cancel-save");
    cancelSave.putClientProperty("studio.actionId", "design.cancel-save");
  }

  JPanel content() {
    return content;
  }

  EditNotice notice() {
    return notice;
  }

  JPanel setupProgress(Runnable cancel) {
    cancelSave.addActionListener(event -> cancel.run());
    return setupProgress;
  }

  private void showSetupProgress(EditSaveProgress progress) {
    saving.setText(progress.message());
    cancelSave.setVisible(progress.showCancel());
    setupProgress.setVisible(progress.message() != null);
  }

  void onPickReference(BiFunction<Consumer<String>, Runnable, Registration> picker) {
    this.picker = picker;
    presentationChanged();
  }

  void onRecoveryNavigation(RecoveryNavigation navigation) {
    this.navigation = navigation;
    presentationChanged();
  }

  void selected(boolean selected) {
    if (this.selected == selected) return;
    this.selected = selected;
    render();
    revealPending();
  }

  void refresh(ReadState read, boolean force) {
    if (force || !read.checking()) request(read, force);
    notice.refresh();
  }

  private void request(ReadState read, boolean force) {
    if (disposed || workspace == null || !force && read.equals(requested)) return;
    requested = read;
    long ticket = ++requestNumber;
    var source = read.siteSource();
    if (accepted != null && accepted.source().connection() != source.connection()) {
      clearReply();
      notice.clear();
    }
    if (accepted == null && !loading) {
      loading = true;
      loadFailure = null;
      presentationChanged();
    }
    if (inFlight != null) inFlight.cancel(false);
    var request = workspace.settings(source.snapshot().orElse(null));
    inFlight = request;
    request.whenComplete((reply, failure) ->
        SwingUtilities.invokeLater(() -> deliver(ticket, source, reply, failure)));
  }

  private void deliver(long ticket, EditSource source, Settings settings, Throwable failure) {
    if (disposed || requestNumber != ticket) return;
    inFlight = null;
    // A new check of a closed file can precede both a new snapshot and its EDT notification.
    if (!source.current(lsp) || requested.designCheckRevision() != lsp.designCheckRevision())
      return;
    loading = false;
    if (failure != null || settings.retained().stale() && lsp.checkingDesign()) {
      clearReply();
      loadFailure =
          failure == null
              ? null
              : loadProblem(
                  failure,
                  "Studio couldn't load site settings.",
                  () -> request(ReadState.capture(lsp, requested.trusted()), true));
      presentationChanged();
    } else {
      acceptedRequest = ticket;
      var reply = new Reply(settings, source);
      boolean changed = !reply.equals(accepted);
      boolean readChanged = !requested.equals(acceptedRead);
      acceptedRead = requested;
      if (changed) {
        accepted = reply;
        retireSupersededForms(settings);
      }
      // A new check can change recovery actions and reference details on the same retained text.
      if (changed || readChanged) presentationChanged();
      revealPending();
    }
    notice.refresh();
    // The last input to a level check can arrive while the Site settings tab is hidden.
    levelSettingsChanged.run();
  }

  private void retireSupersededForms(Settings settings) {
    if (forms.isEmpty()) return;
    var groups = new LinkedHashMap<GroupKey, SettingsGroup>();
    for (var group : settings.groups())
      if (!group.members().isEmpty()) groups.put(new GroupKey(group), group);
    forms
        .entrySet()
        .removeIf(entry -> {
          var next = groups.get(entry.getKey());
          var form = entry.getValue();
          if (next == null) {
            form.dispose();
            return true;
          }
          // A hidden form can lend its draft later, but a superseded picker must release the view.
          if (!selected
              && (!form.canShow(next) || !form.access.equals(access(next, settings.retained()))))
            form.retire();
          return false;
        });
  }

  Optional<LevelSettings> levelSettings(
      String component, String element, WorkspaceClient.Members members) {
    var reply = accepted;
    if (reply == null || !reply.source().current(lsp)) return Optional.empty();
    var settings = reply.settings();
    return levels.resolve(component, element, members, settings, protectionsCurrent(settings));
  }

  private boolean protectionsCurrent(Settings settings) {
    // A check of a closed file can overtake this read before status publishes a new compile.
    return settings.protections().isPresent()
        && acceptedRead.designCheckRevision() == lsp.designCheckRevision()
        && lsp.designCurrent()
        && lsp.completedDesignCheck()
            .map(check -> check.compile() == settings.retained().compile())
            .orElse(true);
  }

  void clearLevelSettings() {
    levels.clear();
  }

  void revealAfterRefresh(Address address) {
    pending = address;
    revealAfter = requestNumber + 1;
  }

  private void revealPending() {
    if (!selected
        || pending == null
        || accepted == null
        || acceptedRequest < revealAfter
        || !accepted.source().current(lsp)) return;
    var form = forms.get(pending.group());
    if (form != null && form.binding == accepted && form.control.showSetting(pending.member()))
      pending = null;
  }

  MemberForm activeForm() {
    return findForm(content);
  }

  DesignMessage.Action recovery(String id) {
    var action = notice.action(id);
    return action == null && loadFailure != null
        ? matchingAction(loadFailure.action(), id)
        : action;
  }

  DesignMessagePanel recoveryDetails() {
    var details = detailsOf(notice);
    return details == null ? detailsOf(content) : details;
  }

  private void presentationChanged() {
    dirty = true;
    render();
  }

  private void render() {
    if (!selected || disposed || !dirty) return;
    dirty = false;
    if (accepted != null) {
      reconcileForms(accepted);
    } else {
      replace(
          content,
          loadFailure != null
              ? new DesignMessagePanel(loadFailure)
              : loading ? Ui.small("Loading settings…", "text-secondary") : null);
    }
  }

  /// Reuse controls for an unchanged group so its unsubmitted draft and keyboard state survive.
  /// Slots keep those controls mounted when a sibling group receives different settings.
  private void reconcileForms(Reply reply) {
    var elements = lsp.elements();
    var references =
        new MemberForm.References(
            elements.stream().map(Element::name).toList(),
            referenceDetails(elements),
            MemberForm.SettingPictures.NONE,
            picker);
    var groups = new ArrayList<GroupKey>();
    for (var group : reply.settings().groups()) {
      if (group.members().isEmpty()) continue;
      var key = new GroupKey(group);
      groups.add(key);
      var access = access(group, reply.settings().retained());
      var groupReferences = usesReferences(group) ? references : NO_REFERENCES;
      var before = forms.get(key);
      if (before == null || !before.rebind(group, access, groupReferences, reply)) {
        forms.put(key, new GroupForm(key, group, access, groupReferences, reply, before));
      }
    }
    if (!groups.equals(layoutGroups)) mountGroups(groups);
  }

  private static boolean usesReferences(SettingsGroup group) {
    return group.members().stream()
        .anyMatch(member ->
            referenceType(member.type())
                || member.fields().stream().anyMatch(field -> referenceType(field.type())));
  }

  private static boolean referenceType(MemberType type) {
    return type == MemberType.ELEMENT || type == MemberType.ELEMENTS;
  }

  private void mountGroups(List<GroupKey> groups) {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    boolean restoreFocus = focus != null && SwingUtilities.isDescendingFrom(focus, content);
    var components = new LinkedHashMap<String, List<JComponent>>();
    for (var key : groups) {
      var id = key.component();
      var section = components.computeIfAbsent(id, ignored -> new ArrayList<>());
      var name = id.substring(id.lastIndexOf('.') + 1);
      if (section.isEmpty()) {
        var heading = Ui.title(Html.literal(MemberNames.label(name)));
        heading.setToolTipText(Html.literal(id));
        section.add(heading);
      }
      if (!name.equals(key.group()))
        section.add(Ui.small(Html.literal(MemberNames.label(key.group())), "text-secondary"));
      section.add(forms.get(key).slot);
    }
    var sections = new ArrayList<JComponent>();
    for (var section : components.values())
      sections.add(Ui.column(StudioTheme.px("space-4"), section.toArray(JComponent[]::new)));
    if (sections.isEmpty())
      sections.add(Ui.small("No extensions provide site settings.", "text-secondary"));
    replace(content, Ui.column(StudioTheme.px("space-12"), sections.toArray(JComponent[]::new)));
    layoutGroups = List.copyOf(groups);
    if (restoreFocus && SwingUtilities.isDescendingFrom(focus, content)) FocusReturn.request(focus);
  }

  /// A locked library takes precedence over a stale binding or an unsupported file creation.
  private Access access(SettingsGroup group, Retained retained) {
    var lockedBlock = group.block().filter(block -> locked(block.path()));
    if (lockedBlock.isPresent()) return new Access(lockedReason(lockedBlock.orElseThrow().path()));
    if (outdated(lsp, retained)) {
      var finding = blockingFinding(lsp, retained);
      return new Access(readOnlyReason(finding), finding, navigation.openFinding(), null);
    }
    if (group.block().isPresent() || group.supportsCreation()) return Access.EDITABLE;
    return navigation.hasSettingsFile().getAsBoolean()
        ? new Access(
            "Add these site settings in settings.ae. This engine can't add them from the Inspector.",
            null,
            null,
            navigation.openSettingsFile())
        : new Access(
            "Create settings.ae before adding these site settings. This engine can't add them from the Inspector.");
  }

  private void clearReply() {
    accepted = null;
    acceptedRead = null;
    levels.clear();
    forms.values().forEach(GroupForm::dispose);
    forms.clear();
    layoutGroups = null;
    replace(content, null);
  }

  void dispose() {
    disposed = true;
    if (inFlight != null) inFlight.cancel(false);
    inFlight = null;
    pending = null;
    notice.clear();
    clearReply();
  }

  /// A reused control may submit against its new binding. A submission already in flight keeps the
  /// exact reply it started from, even if it came from a control that still looks the same.
  private final class GroupForm {
    private final GroupKey key;
    private SettingsGroup group;
    private final Access access;
    private final MemberForm.References references;
    private final WorkspaceClient.GroupTarget target;
    private final List<Member> required;
    private final JPanel slot;
    private final MemberForm control;
    private Reply binding;
    private boolean locallySaved;
    private boolean retired;

    GroupForm(
        GroupKey key,
        SettingsGroup group,
        Access access,
        MemberForm.References references,
        Reply reply,
        GroupForm before) {
      this.key = key;
      this.group = group;
      this.access = access;
      this.references = references;
      binding = reply;
      target = new WorkspaceClient.GroupTarget(group.group());
      required =
          group.block().isPresent()
              ? List.of()
              : group.members().stream().filter(Member::required).toList();
      slot = before == null ? new StudioPanel(new BorderLayout()) : before.slot;
      slot.setOpaque(false);
      control =
          MemberForm.siteSettings(
              group.members(),
              references,
              access.reason(),
              this::submitMember,
              actions,
              MemberPresentation.from(group),
              group.effective(),
              required,
              this::submitSetup,
              access.button(),
              before != null && before.canRestore(group) ? before.control : null);
      control.onInputChanged(notice::refresh);
      control.onHelp(text -> {});
      if (before != null) before.retire();
      replace(slot, control);
    }

    boolean rebind(
        SettingsGroup group, Access access, MemberForm.References references, Reply reply) {
      if (!this.access.equals(access) || !this.references.equals(references) || !canShow(group))
        return false;
      this.group = group;
      binding = reply;
      locallySaved = false;
      return true;
    }

    private boolean canShow(SettingsGroup next) {
      return !retired && (group.equals(next) && !locallySaved || showsGroup(next));
    }

    /// Restore staged values only while the declaration and its validation still agree.
    private boolean canRestore(SettingsGroup next) {
      if (!group.presentation().equals(next.presentation())
          || group.members().size() != next.members().size()) return false;
      for (int i = 0; i < next.members().size(); i++) {
        var before = group.members().get(i);
        var after = next.members().get(i);
        if (!before.name().equals(after.name())
            || before.type() != after.type()
            || before.required() != after.required()
            || !before.words().equals(after.words())
            || !before.fields().equals(after.fields())) return false;
      }
      return true;
    }

    // A range can move without changing anything the controls show. The next edit must still
    // use the new declaration's range, which is why rebind also updates the group.
    private boolean showsGroup(SettingsGroup next) {
      return group.block().map(SettingsBlock::path).equals(next.block().map(SettingsBlock::path))
          && group.supportsCreation() == next.supportsCreation()
          && group.presentation().equals(next.presentation())
          && group.groups().equals(next.groups())
          && group.effective().equals(next.effective())
          && control.displays(next.members());
    }

    private void submitMember(
        String member,
        Optional<MemberValue> value,
        BooleanSupplier unchanged,
        Consumer<MemberForm.Submission> done) {
      var reply = binding;
      var declarations = group.members();
      var label =
          MemberNames.label(
              member,
              Optional.ofNullable(group.presentation().get(member))
                  .flatMap(WorkspaceClient.MemberFacts::label));
      var request =
          new WorkspaceClient.PrintRequest(
              target, member, value, Optional.of(reply.settings().retained().snapshot()));
      edit.accept(
          new Edit(
              () -> printMember(workspace, request, declarations),
              reply.source(),
              access.reason(),
              "Set " + label,
              label,
              label + " updated.",
              current(reply, unchanged),
              progress -> control.saveProgress(member, progress),
              new Address(key, member),
              afterSave(done)));
    }

    private void submitSetup(
        Map<String, MemberValue> values,
        BooleanSupplier unchanged,
        Consumer<MemberForm.Submission> done) {
      var reply = binding;
      var snapshot = reply.settings().retained().snapshot();
      edit.accept(
          new Edit(
              () -> workspace.printInitialSettings(target, values, snapshot),
              reply.source(),
              access.reason(),
              "Set site settings",
              "Site settings",
              "Site settings updated.",
              current(reply, unchanged),
              SiteSettingsPage.this::showSetupProgress,
              new Address(key, required.getFirst().name()),
              afterSave(done)));
    }

    private Consumer<MemberForm.Submission> afterSave(Consumer<MemberForm.Submission> done) {
      return result -> {
        locallySaved |= result.applied();
        done.accept(result);
      };
    }

    private BooleanSupplier current(Reply reply, BooleanSupplier unchanged) {
      return () -> accepted == reply && forms.get(key) == this && unchanged.getAsBoolean();
    }

    void dispose() {
      retire();
      slot.removeAll();
    }

    void retire() {
      if (retired) return;
      retired = true;
      control.dispose();
    }
  }
}
