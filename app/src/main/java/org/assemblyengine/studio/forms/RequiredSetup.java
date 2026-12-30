package org.assemblyengine.studio.forms;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// A site's required settings, staged together and saved in one write before any other setting.
///
/// Staging is open from Add site setting until a save is applied or the person cancels. Staged
/// values live in the form's values and leave them on cancel. A save's answer can arrive after the
/// form is closed: the write still ends then, but nothing is shown.
final class RequiredSetup {
  /// What the form does when staging changes.
  interface Updates {
    void rerender();

    void focusFirst(String member);

    void focusAddSetting();

    void focus(JComponent target);

    /// The staged values changed which shapes the form shows.
    void shapesChanged();
  }

  /// A form with nothing to set up: element settings, or a site whose settings exist.
  static final RequiredSetup NONE = new RequiredSetup();

  private final List<Member> required;
  private final MemberForm.@Nullable SubmitFirstSettings submit;
  private final @Nullable FormValues values;
  private final @Nullable PendingWrite write;
  private final @Nullable Updates updates;
  private final Set<String> invalid = new HashSet<>();
  private boolean open;
  private boolean created;
  private boolean closed;
  private @Nullable Page page;

  /// What actions() built for the staging page.
  private record Page(JButton save, JButton cancel, JLabel refusal, JLabel progress) {}

  RequiredSetup(
      List<Member> required,
      MemberForm.@Nullable SubmitFirstSettings submit,
      @Nullable FormValues values,
      @Nullable PendingWrite write,
      @Nullable Updates updates) {
    this.required = List.copyOf(required);
    this.submit = submit;
    this.values = values;
    this.write = write;
    this.updates = updates;
  }

  private RequiredSetup() {
    this(List.of(), null, null, null, null);
    created = true;
  }

  /// Whether the site still lacks its required settings.
  boolean needed() {
    return !created;
  }

  boolean staging() {
    return needed() && open;
  }

  List<Member> required() {
    return required;
  }

  boolean requires(Member member) {
    return required.contains(member);
  }

  /// Save and Cancel, with the save's progress and refusal, for the staging page.
  JComponent actions(BiConsumer<JButton, String> onAction) {
    String settings = Objects.requireNonNull(values).settingName() + " settings";
    var save = Buttons.primary("Save " + settings, Buttons.Height.COMPACT);
    save.setName("saveRequiredSiteSettings");
    onAction.accept(save, "inspector.saveRequiredSiteSettings");
    var cancel = Buttons.link("Cancel", Buttons.Height.COMPACT);
    cancel.setName("cancelRequiredSiteSettings");
    onAction.accept(cancel, "inspector.cancelRequiredSiteSettings");
    var refusal = Ui.small("", "danger-text");
    refusal.setName("requiredSiteSettingsRefusal");
    refusal.setVisible(false);
    var progress = Ui.small("Saving " + settings + "…", "text-secondary");
    progress.setName("requiredSiteSettingsProgress");
    page = new Page(save, cancel, refusal, progress);
    updateActions();
    return Ui.column(StudioTheme.px("space-2"), new FormLine(save, cancel), progress, refusal);
  }

  boolean ready() {
    if (!staging() || write().pending() || !invalid.isEmpty()) return false;
    for (var member : required) {
      if (!MemberCollections.complete(values().value(member))) return false;
    }
    return true;
  }

  void updateActions() {
    boolean ready = ready();
    var built = page();
    built.save().setEnabled(ready);
    boolean pending = write().pending();
    built.progress().setVisible(pending);
    built
        .save()
        .setToolTipText(
            pending || ready ? null : "Fill in each required setting and fix any errors.");
    built.cancel().setEnabled(!pending);
  }

  /// Records whether a staged field's text can be saved.
  void validity(String field, boolean valid) {
    if (valid) invalid.remove(field);
    else invalid.add(field);
    updateActions();
  }

  /// A staged field's value was accepted.
  void accepted(String field) {
    invalid.remove(field);
  }

  void start() {
    open = true;
    updates().rerender();
    updates().focusFirst(required.getFirst().name());
  }

  void cancel() {
    open = false;
    invalid.clear();
    for (var member : required) values().put(member, null);
    updates().shapesChanged();
    updates().rerender();
    updates().focusAddSetting();
  }

  void save() {
    var submitted = new LinkedHashMap<String, MemberValue>();
    for (var member : required) submitted.put(member.name(), values().value(member));
    var write = write();
    var updates = updates();
    write.begin();
    updates.rerender();
    int version = write.version();
    // A form that stages was given somewhere to submit.
    Objects.requireNonNull(submit)
        .write(
            submitted,
            () -> !closed && version == write.version(),
            result -> {
              write.end();
              if (closed) return;
              if (result.applied()) {
                open = false;
                created = true;
              }
              updates.rerender();
              if (!result.applied()) {
                var reason = result.inlineError();
                // Each rerender above built a staging page.
                var built = page();
                if (reason != null) built.refusal().setText(Html.literal(reason));
                built.refusal().setVisible(reason != null);
                updates.focus(built.save());
              } else {
                updates.focusFirst(required.getFirst().name());
              }
            });
  }

  /// Carries open staging over from the form this one replaces.
  void restore(RequiredSetup previous, FormValues previousValues) {
    if (!previous.staging() || !needed()) return;
    open = true;
    for (var member : required) {
      var value = previousValues.written(member);
      if (value != null) values().put(member, value);
    }
    invalid.addAll(previous.invalid);
    updates().shapesChanged();
  }

  /// NONE has no values, write or updates. It never stages, so nothing asks it for them.
  private FormValues values() {
    return Objects.requireNonNull(values);
  }

  private PendingWrite write() {
    return Objects.requireNonNull(write);
  }

  private Updates updates() {
    return Objects.requireNonNull(updates);
  }

  /// Built by actions(), which the staging page calls before anything updates it.
  private Page page() {
    return Objects.requireNonNull(page);
  }

  /// A save answered after this closes ends its write and shows nothing.
  void close() {
    // NONE is shared and never saves, so it keeps no state.
    if (this != NONE) closed = true;
  }
}
