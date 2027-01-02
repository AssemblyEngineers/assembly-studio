package org.assemblyengine.studio.workspace.inspector;

import static org.assemblyengine.studio.workspace.inspector.DesignMessagePanel.detailsOf;
import static org.assemblyengine.studio.workspace.inspector.DesignMessagePanel.recoveryButton;
import static org.assemblyengine.studio.workspace.inspector.DesignMessagePanel.replace;
import static org.assemblyengine.studio.workspace.inspector.RecoveryNavigation.OPEN_BLOCKING_FINDING;
import static org.assemblyengine.studio.workspace.inspector.RecoveryNavigation.OPEN_SETTINGS_FILE;

import java.awt.BorderLayout;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import org.jspecify.annotations.Nullable;

/// Owns the site's settings reply and its optional Swing presentation on the event thread.
/// Extensions can read the accepted reply before any settings controls have been built.
final class SiteSettingsPage extends StudioPanel {
  private final LanguageServer lsp;
  private final SettingsAccess access;
  private final @Nullable WorkspaceClient workspace;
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
  private @Nullable ReadState requested;
  private @Nullable ReadState acceptedRead;
  private @Nullable CompletableFuture<Settings> inFlight;
  private long requestNumber;
  private long acceptedRequest;
  private @Nullable Reply accepted;
  private boolean loading;
  private @Nullable DesignMessage loadFailure;
  private @Nullable List<GroupKey> layoutGroups;
  private boolean selected;
  private boolean dirty = true;
  private boolean disposed;
  private @Nullable BiFunction<Consumer<String>, Runnable, Registration> picker;
  private RecoveryNavigation navigation = RecoveryNavigation.NONE;
  private @Nullable Address pending;
  private long revealAfter;
  private BooleanSupplier holding = () -> false;
  private BooleanSupplier queues = () -> false;
  private boolean deferred;

  private record Reply(Settings settings, EditSource source) {}

  record GroupKey(String component, String group) {
    GroupKey(SettingsGroup group) {
      this(group.component(), group.group());
    }
  }

  record Address(GroupKey group, String member) {}

  record Edit(
      WaitingPrint print,
      EditSource source,
      @Nullable String readOnly,
      String historyName,
      String label,
      String success,
      BooleanSupplier inputCurrent,
      Consumer<EditSaveProgress> progress,
      Address address,
      Consumer<MemberForm.Submission> done) {}

  private record Access(
      @Nullable String reason,
      @Nullable Diagnostic finding,
      @Nullable Consumer<Diagnostic> openFinding,
      @Nullable Runnable openFile) {
    static final Access EDITABLE = new Access(null, null, null, null);

    Access(String reason) {
      this(reason, null, null, null);
    }

    @Nullable JButton button() {
      if (openFinding != null && finding != null)
        return recoveryButton(
            OPEN_BLOCKING_FINDING, "Open finding", () -> openFinding.accept(finding));
      return openFile == null
          ? null
          : recoveryButton(OPEN_SETTINGS_FILE, "Open settings.ae", openFile);
    }
  }

  private static final MemberForm.References NO_REFERENCES = new MemberForm.References(List.of());

  private @Nullable String assemblyName;

  void useAssemblySettings(String name) {
    assemblyName = name;
  }

  String title() {
    return assemblyName != null ? "Assembly settings" : "Site settings";
  }

  private String settings() {
    return assemblyName != null ? "assembly settings" : "site settings";
  }

  SiteSettingsPage(
      LanguageServer lsp,
      SettingsAccess access,
      @Nullable WorkspaceClient workspace,
      Consumer<String> actions,
      Consumer<Edit> edit,
      Runnable levelSettingsChanged) {
    super(new BorderLayout());
    this.lsp = lsp;
    this.access = access;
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

  /// @param holding whether an edit of these forms waits for the design check
  /// @param queues whether another edit would be taken on behind it
  void holdWhile(BooleanSupplier holding, BooleanSupplier queues) {
    this.holding = holding;
    this.queues = queues;
  }

  /// Whether a reading was put off for a waiting edit and hasn't been made since.
  boolean deferred() {
    return deferred;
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
    if (holds(read)) defer();
    else if (force || !read.checking()) request(read, force);
    notice.refresh();
  }

  /// The forms that hold a waiting edit stay as they are until it is answered.
  private boolean holds(ReadState read) {
    return holding.getAsBoolean()
        && accepted != null
        && accepted.source().connection() == read.connection();
  }

  private void defer() {
    deferred = true;
    requested = null;
    requestNumber++;
    if (inFlight != null) inFlight.cancel(false);
    inFlight = null;
  }

  private void request(ReadState read, boolean force) {
    if (disposed || workspace == null || !force && read.equals(requested)) return;
    requested = read;
    deferred = false;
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

  private void deliver(
      long ticket, EditSource source, @Nullable Settings settings, @Nullable Throwable failure) {
    if (disposed || requestNumber != ticket) return;
    inFlight = null;
    // Only defer drops the request, and it retires the ticket as it does.
    var read = Objects.requireNonNull(requested);
    if (holds(read)) {
      defer();
      return;
    }
    // A new check of a closed file can precede both a new snapshot and its EDT notification.
    if (!source.current(lsp) || read.designCheckRevision() != lsp.designCheckRevision()) return;
    loading = false;
    // A read that did not fail has its settings.
    if (failure != null
        || Objects.requireNonNull(settings).retained().stale() && lsp.checkingDesign()) {
      clearReply();
      loadFailure =
          failure == null
              ? null
              : DesignMessage.loadProblem(
                  failure,
                  "Studio couldn’t load " + settings() + ".",
                  () -> request(ReadState.capture(lsp, read.trusted()), true));
      presentationChanged();
    } else {
      acceptedRequest = ticket;
      var reply = new Reply(settings, source);
      boolean changed = !reply.equals(accepted);
      boolean readChanged = !read.equals(acceptedRead);
      acceptedRead = read;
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
    // An accepted reply keeps the read it answered.
    return settings.protections().isPresent()
        && Objects.requireNonNull(acceptedRead).designCheckRevision() == lsp.designCheckRevision()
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

  @Nullable MemberForm activeForm() {
    return findForm(content);
  }

  /// The form that holds focus under `parent`, or else the one used most recently.
  private static @Nullable MemberForm findForm(Container parent) {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    MemberForm latest = null;
    for (var child : parent.getComponents()) {
      if (child instanceof MemberForm form) {
        if (focus != null && SwingUtilities.isDescendingFrom(focus, form)) return form;
        if (latest == null || form.lastInteraction() > latest.lastInteraction()) latest = form;
      } else if (child instanceof Container container) {
        var found = findForm(container);
        if (found != null && (latest == null || found.lastInteraction() > latest.lastInteraction()))
          latest = found;
      }
    }
    return latest;
  }

  DesignMessage.@Nullable Action recovery(String id) {
    var action = notice.action(id);
    return action == null && loadFailure != null
        ? DesignMessage.Action.matching(loadFailure.action(), id)
        : action;
  }

  @Nullable DesignMessagePanel recoveryDetails() {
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
            DesignNames.references(elements),
            MemberForm.SettingPictures.NONE,
            picker,
            null,
            DesignNames.spellings(elements, assemblyName));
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
      // reconcileForms gave each listed group its form.
      section.add(Objects.requireNonNull(forms.get(key)).slot);
    }
    var sections = new ArrayList<JComponent>();
    for (var section : components.values())
      sections.add(Ui.column(StudioTheme.px("space-4"), section.toArray(JComponent[]::new)));
    if (sections.isEmpty())
      sections.add(Ui.small("No extensions provide " + settings() + ".", "text-secondary"));
    replace(content, Ui.column(StudioTheme.px("space-12"), sections.toArray(JComponent[]::new)));
    layoutGroups = List.copyOf(groups);
    if (restoreFocus && SwingUtilities.isDescendingFrom(focus, content)) FocusReturn.request(focus);
  }

  /// A locked library takes precedence over a stale binding or an unsupported file creation.
  private Access access(SettingsGroup group, Retained retained) {
    var lockedBlock = group.block().filter(block -> SettingsAccess.locked(block.path()));
    if (lockedBlock.isPresent())
      return new Access(SettingsAccess.lockedReason(lockedBlock.orElseThrow().path()));
    if (access.outdated(retained)) {
      var finding = access.blockingFinding(retained);
      return new Access(access.readOnlyReason(finding), finding, navigation.openFinding(), null);
    }
    if (group.block().isPresent() || group.supportsCreation()) return Access.EDITABLE;
    return navigation.hasSettingsFile().getAsBoolean()
        ? new Access(
            "Add these "
                + settings()
                + " in settings.ae. This engine can’t add them from the Inspector.",
            null,
            null,
            navigation.openSettingsFile())
        : new Access(
            "Create settings.ae before adding these "
                + settings()
                + ". This engine can’t add them from the Inspector.");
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

  /// A form comes from a reply, which only a workspace gives.
  private WorkspaceClient client() {
    return Objects.requireNonNull(workspace);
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
    private final SeenValues seen = new SeenValues();
    private boolean locallySaved;
    private boolean retired;

    GroupForm(
        GroupKey key,
        SettingsGroup group,
        Access access,
        MemberForm.References references,
        Reply reply,
        @Nullable GroupForm before) {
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
              before != null && before.canRestore(group) ? before.control : null,
              assemblyName != null);
      control.onInputChanged(notice::refresh);
      control.onHelp(text -> {});
      control.queuesEdits(queues);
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
      seen.clear();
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
        if (!before.sameDeclarationAs(after)) return false;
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
      var presentations = MemberPresentation.from(group);
      var label =
          MemberNames.label(
              member,
              Optional.ofNullable(group.presentation().get(member))
                  .flatMap(WorkspaceClient.MemberFacts::label));
      var request =
          new WorkspaceClient.PrintRequest(
              target, member, value, Optional.of(reply.settings().retained().snapshot()));
      var address = new Address(key, member);
      var print =
          new WaitingPrint(
              lsp,
              label,
              address,
              reply.source(),
              () -> MemberPrint.print(client(), request, declarations, presentations),
              reprint(
                  Map.of(member, shown(member)),
                  label,
                  (now, snapshot) ->
                      MemberPrint.print(
                          client(),
                          new WorkspaceClient.PrintRequest(
                              target, member, value, Optional.of(snapshot)),
                          now.members(),
                          MemberPresentation.from(now))));
      edit.accept(
          new Edit(
              print,
              reply.source(),
              access.reason(),
              "Set " + label,
              label,
              label + " updated.",
              current(print, reply, unchanged),
              progress -> control.saveProgress(member, progress),
              address,
              afterSave(Map.of(member, value), done)));
    }

    private void submitSetup(
        Map<String, MemberValue> values,
        BooleanSupplier unchanged,
        Consumer<MemberForm.Submission> done) {
      var reply = binding;
      var snapshot = reply.settings().retained().snapshot();
      var shown = new LinkedHashMap<String, Supplier<Optional<MemberValue>>>();
      var written = new LinkedHashMap<String, Optional<MemberValue>>();
      values.forEach((name, value) -> {
        shown.put(name, shown(name));
        written.put(name, Optional.of(value));
      });
      var address = new Address(key, required.getFirst().name());
      boolean hadBlock = group.block().isPresent();
      var print =
          new WaitingPrint(
              lsp,
              title(),
              key,
              reply.source(),
              () -> client().printInitialSettings(target, values, snapshot),
              reprint(
                  shown,
                  title(),
                  // The settings block this would add may have been added meanwhile.
                  (now, latest) ->
                      now.block().isPresent() == hadBlock
                          ? client().printInitialSettings(target, values, latest)
                          : WaitingPrint.refused(
                              title() + " wasn’t updated because the design changed.")));
      edit.accept(
          new Edit(
              print,
              reply.source(),
              access.reason(),
              "Set " + settings(),
              title(),
              title() + " updated.",
              current(print, reply, unchanged),
              SiteSettingsPage.this::showSetupProgress,
              address,
              afterSave(written, done)));
    }

    private Supplier<Optional<MemberValue>> shown(String member) {
      return seen.of(
          member,
          SiteReprint.named(group, member).flatMap(Member::written).map(Member.Written::value));
    }

    private SiteReprint reprint(
        Map<String, Supplier<Optional<MemberValue>>> shown,
        String label,
        BiFunction<SettingsGroup, String, CompletableFuture<WorkspaceClient.PrintResult>> print) {
      return new SiteReprint(
          client(),
          group,
          shown,
          (now, retained) -> SiteSettingsPage.this.access(now, retained).reason(),
          label,
          print);
    }

    private Consumer<MemberForm.Submission> afterSave(
        Map<String, Optional<MemberValue>> written, Consumer<MemberForm.Submission> done) {
      return result -> {
        if (result.applied()) {
          locallySaved = true;
          written.forEach(seen::saved);
        }
        done.accept(result);
      };
    }

    private BooleanSupplier current(WaitingPrint print, Reply reply, BooleanSupplier unchanged) {
      return () ->
          (print.held() || accepted == reply && forms.get(key) == this) && unchanged.getAsBoolean();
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
