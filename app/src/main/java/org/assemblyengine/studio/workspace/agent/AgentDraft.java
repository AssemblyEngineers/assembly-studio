package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;

/// The message being written and everything that will travel with it.
///
/// A draft belongs to the pane, not to a connection or a turn, so it survives a disconnect and a
/// switch to another pane. Its invariants:
///
/// - An attachment keeps the note and the file stamp it had when it was attached. Selecting another
///   note, or the note or file changing, never alters it. [#stale] says when what it holds no
///   longer matches the site, as the draft last read it, and only [#refresh] or [#remove] resolves
///   that.
/// - What the pane shows is what [#outgoing] returns, plus the site details every message carries.
///
/// Notes are the one thing a builder attaches by hand. What is selected, the open file and the
/// findings already travel with every message as site details.
final class AgentDraft {
  /// What a note's file looked like when the note was attached, so a later change can be seen.
  record FileStamp(long modified, long size) {
    static final FileStamp ABSENT = new FileStamp(-1, -1);

    static FileStamp of(Path file) {
      try {
        return new FileStamp(Files.getLastModifiedTime(file).toMillis(), Files.size(file));
      } catch (IOException missing) {
        return ABSENT;
      }
    }
  }

  /// A note as it was when the builder attached it, with the stamp of the file it is about.
  record Attached(Annotation note, Optional<FileStamp> file) {}

  /// How an attachment compares with the site now.
  enum Freshness {
    CURRENT(""),
    NOTE_CHANGED("This note changed after you attached it."),
    FILE_CHANGED("The file this note is about changed after you attached it."),
    NOTE_REMOVED("This note was deleted after you attached it.");

    private final String says;

    Freshness(String says) {
      this.says = says;
    }

    String says() {
      return says;
    }
  }

  /// What a stale attachment stops Send with.
  static final String STALE_REASON = "Refresh or remove the attachment that changed first.";

  /// What Send waits on while an attached note's file is still being read.
  static final String PENDING_REASON = "Wait for the attachment to finish loading.";

  private final Path site;
  private final Supplier<List<Annotation>> notes;
  private final Supplier<String> context;
  private final Runnable changed;
  private final Function<Path, FileStamp> stamps;
  private final DraftField field = new DraftField();
  private final JScrollPane scroll = new JScrollPane(field);
  private final JPanel box = new StudioPanel(new BorderLayout());
  private final Map<String, Chip> chips = new LinkedHashMap<>();
  private final JPanel attachments = Ui.stack(StudioTheme.px("space-4"));
  private final Prose siteDetails = Prose.small("", "text-secondary");
  private final JTextArea siteDetailsFull = AgentPanel.note("", "text-primary");
  private final Disclosure siteDetailsDisclosure;
  private final JPanel view;
  private boolean locked;
  // A note's file changes outside Studio and nothing reports it, so an attachment that names a
  // file is compared with the disk while it is held. Notes report their own changes once watched.
  private final Timer watch = new Timer(1_000, event -> poll());
  private Runnable stopNotes;
  // The disk is read off the event thread, since a network folder can take seconds to answer. One
  // read runs at a time, and its answer is dropped if the attachments changed or the draft closed
  // while it ran: it would describe files the draft no longer holds as they were.
  private boolean reading;
  private long attachmentsVersion;
  private boolean closed;
  // Attach and refresh stamp a note's file here, one read at a time and in the order asked.
  private final ExecutorService reader =
      Executors.newSingleThreadExecutor(
          Thread.ofVirtual().name("agent-draft-stamps-", 0).factory());

  /// @param site the site's folder, where a note's file is looked for
  /// @param notes the notes the site has now
  /// @param context what a message carries about the site, read when it is sent
  /// @param changed runs when the draft's text or attachments change
  AgentDraft(
      Path site, Supplier<List<Annotation>> notes, Supplier<String> context, Runnable changed) {
    this(site, notes, context, changed, FileStamp::of);
  }

  /// @param stamps reads a note's file, which may be slow on a network folder
  AgentDraft(
      Path site,
      Supplier<List<Annotation>> notes,
      Supplier<String> context,
      Runnable changed,
      Function<Path, FileStamp> stamps) {
    this.stamps = stamps;
    this.site = site;
    this.notes = notes;
    this.context = context;
    this.changed = changed;
    field.setName("agentComposer");
    field.getAccessibleContext().setAccessibleName("Message to agent");
    scroll.setBorder(null);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    buildBox();
    field
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                edited();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                edited();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                edited();
              }
            });
    siteDetails.setName("agentSiteDetails");
    siteDetailsFull.setName("agentSiteDetailsFull");
    siteDetailsFull.setFont(StudioTheme.font("code-small"));
    siteDetailsDisclosure =
        new Disclosure("What Studio sends", "agentSiteDetailsToggle", siteDetailsFull);
    attachments.setName("agentAttachments");
    view = Ui.stack(StudioTheme.px("space-4"), attachments, siteDetails, siteDetailsDisclosure);
    view.setName("agentDraftContext");
  }

  private void buildBox() {
    int inset = StudioTheme.px("space-6");
    int ring = StudioTheme.px("stroke-focus");
    var bezel = Ui.outline("border-control", StudioTheme.px("stroke-hairline"), true);
    var base = BorderFactory.createCompoundBorder(bezel, Ui.pad(inset, inset, inset, inset));
    var normal = BorderFactory.createCompoundBorder(Ui.pad(ring, ring, ring, ring), base);
    var focused = BorderFactory.createCompoundBorder(Ui.outline("focus-ring", ring, true), base);
    box.setBorder(normal);
    StudioTheme.bg(box, "surface-editor");
    box.setOpaque(true);
    box.add(scroll);
    field.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            box.setBorder(focused);
          }

          @Override
          public void focusLost(FocusEvent event) {
            box.setBorder(normal);
          }
        });
  }

  /// The bordered box the message is typed in.
  JComponent box() {
    return box;
  }

  /// The attachments and the site details line, which sit above the box.
  JComponent view() {
    return view;
  }

  JTextArea field() {
    return field;
  }

  String text() {
    return field.getText();
  }

  void setText(String text) {
    field.setText(text);
  }

  /// Makes Ctrl and Enter, or Cmd and Enter, run `send`, since Enter alone writes a new line.
  void sendWith(Runnable send) {
    var action =
        new AbstractAction() {
          @Override
          public void actionPerformed(ActionEvent event) {
            send.run();
          }
        };
    field.getActionMap().put("agent.send", action);
    for (int modifier : new int[] {KeyEvent.CTRL_DOWN_MASK, KeyEvent.META_DOWN_MASK})
      field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, modifier), "agent.send");
  }

  /// Stops the attachments and the text changing while a message is being prepared.
  void lock(boolean locked) {
    this.locked = locked;
    field.setEditable(!locked);
    for (var chip : chips.values()) chip.allow(!locked);
  }

  private void poll() {
    if (stopNotes == null) check();
    if (reading) return;
    var files = new LinkedHashMap<Chip, Path>();
    for (var chip : chips.values())
      chip.attached
          .note()
          .file()
          .ifPresent(name -> files.put(chip, site.resolve(name).normalize()));
    if (files.isEmpty()) return;
    reading = true;
    long version = attachmentsVersion;
    Thread.ofVirtual()
        .name("agent-draft-files")
        .start(() -> {
          var read = new LinkedHashMap<Chip, FileStamp>();
          try {
            files.forEach((chip, file) -> read.put(chip, stamps.apply(file)));
          } finally {
            SwingUtilities.invokeLater(() -> {
              reading = false;
              if (closed || version != attachmentsVersion || read.size() != files.size()) return;
              // A chip still waiting for its attach stamp has nothing to compare with yet.
              read.forEach((chip, stamp) -> {
                if (!chip.pending) chip.onDisk = Optional.of(stamp);
              });
              check();
            });
          }
        });
  }

  private void check() {
    for (var entry : chips.entrySet())
      if (freshness(entry.getKey()) != entry.getValue().shown) {
        refresh();
        changed.run();
        return;
      }
  }

  /// Hears note changes from `subscribe`, which returns a handle that stops them. Until this is
  /// called the draft also compares notes on its timer.
  void watchNotes(Function<Runnable, Runnable> subscribe) {
    if (stopNotes != null) stopNotes.run();
    stopNotes = subscribe.apply(this::check);
    syncWatch();
  }

  private void syncWatch() {
    boolean poll =
        chips.values().stream()
            .anyMatch(chip -> stopNotes == null || chip.attached.file().isPresent());
    if (poll && !closed) watch.start();
    else watch.stop();
  }

  /// Stops watching the site.
  void close() {
    closed = true;
    attachmentsVersion++;
    reader.shutdown();
    watch.stop();
    if (stopNotes != null) stopNotes.run();
    stopNotes = null;
  }

  boolean hasAttachments() {
    return !chips.isEmpty();
  }

  boolean isAttached(Annotation note) {
    var held = chips.get(note.id());
    return held != null && held.attached.note().equals(note);
  }

  /// Attaches `note`. A note that is already attached is brought up to date, never added twice.
  void attach(Annotation note) {
    var attached = new Attached(note, Optional.empty());
    attachmentsVersion++;
    var existing = chips.get(note.id());
    var chip = existing != null ? existing : new Chip(attached);
    if (existing != null) {
      existing.hold(attached);
    } else {
      chips.put(note.id(), chip);
      attachments.add(chip);
    }
    stamp(chip, note);
    syncWatch();
    refresh();
    changed.run();
  }

  /// Removes the attachment for the note with this id.
  void remove(String id) {
    var chip = chips.remove(id);
    if (chip == null) return;
    attachmentsVersion++;
    attachments.remove(chip);
    attachments.revalidate();
    attachments.repaint();
    syncWatch();
    refresh();
    changed.run();
  }

  /// Removes the attachment added last.
  void removeLast() {
    chips.keySet().stream().reduce((first, second) -> second).ifPresent(this::remove);
  }

  /// Brings the attachment with this id up to what the site has now.
  void refresh(String id) {
    var chip = chips.get(id);
    if (chip == null) return;
    attachmentsVersion++;
    notes.get().stream()
        .filter(note -> note.id().equals(id))
        .findFirst()
        .ifPresent(note -> {
          chip.hold(new Attached(note, Optional.empty()));
          stamp(chip, note);
        });
    refresh();
    changed.run();
  }

  /// Reads the stamp of the note's file off the event thread, which a network folder can hold for
  /// seconds. Until the answer lands the chip is pending and Send waits. Reads run one after
  /// another, and an answer applies only if the chip still holds the same request, so a later
  /// refresh, a removal or a close makes an earlier answer a no-op.
  private void stamp(Chip chip, Annotation note) {
    long request = ++chip.request;
    chip.pending = note.file().isPresent();
    if (!chip.pending) return;
    var file = site.resolve(note.file().get()).normalize();
    try {
      reader.execute(() -> {
        var read = FileStamp.ABSENT;
        try {
          read = stamps.apply(file);
        } finally {
          var stamp = read;
          SwingUtilities.invokeLater(() -> land(chip, request, note, stamp));
        }
      });
    } catch (RejectedExecutionException closedDraft) {
      chip.pending = false;
    }
  }

  private void land(Chip chip, long request, Annotation note, FileStamp stamp) {
    if (closed || chips.get(note.id()) != chip || chip.request != request) return;
    chip.pending = false;
    chip.hold(new Attached(note, Optional.of(stamp)));
    // Only a chip that holds a file stamp is polled, so the timer may need to start now.
    syncWatch();
    refresh();
    changed.run();
  }

  Freshness freshness(String id) {
    var chip = chips.get(id);
    if (chip == null) return Freshness.CURRENT;
    var now = notes.get().stream().filter(note -> note.id().equals(id)).findFirst();
    if (now.isEmpty()) return Freshness.NOTE_REMOVED;
    if (!now.get().equals(chip.attached.note())) return Freshness.NOTE_CHANGED;
    return chip.onDisk.equals(chip.attached.file()) ? Freshness.CURRENT : Freshness.FILE_CHANGED;
  }

  /// Why Send must wait, or null: a held note that no longer matches the site is never sent as if
  /// it did.
  String stale() {
    for (var chip : chips.values()) if (chip.pending) return PENDING_REASON;
    for (var id : chips.keySet()) if (freshness(id) != Freshness.CURRENT) return STALE_REASON;
    return null;
  }

  /// What the message carries beside its text, in the order the agent reads it.
  List<AgentTurnLifecycle.Attachment> outgoing() {
    var out = new ArrayList<AgentTurnLifecycle.Attachment>();
    for (var chip : chips.values())
      out.add(
          new AgentTurnLifecycle.Attachment(
              chip.attached.note(), AnnotationsPanel.copyText(chip.attached.note())));
    return out;
  }

  /// Drops what a sent message carried. Text typed after it was sent stays.
  void sent(List<AgentTurnLifecycle.Attachment> sent) {
    attachmentsVersion++;
    for (var attachment : sent) {
      var chip = chips.get(attachment.annotation().id());
      if (chip != null && chip.attached.note().equals(attachment.annotation())) {
        chips.remove(attachment.annotation().id());
        attachments.remove(chip);
      }
    }
    attachments.revalidate();
    attachments.repaint();
    syncWatch();
    refresh();
  }

  /// Brings what the pane shows up to date with the site. Only words that differ are set, since
  /// setting the same words again would announce them again.
  void refresh() {
    for (var entry : chips.entrySet()) entry.getValue().show(freshness(entry.getKey()));
    var line = summary();
    if (!line.equals(siteDetails.getText())) siteDetails.setText(line);
    if (siteDetailsFull.isShowing() || siteDetailsDisclosure.toggle().isSelected()) {
      var full = context.get();
      if (!full.equals(siteDetailsFull.getText())) siteDetailsFull.setText(full);
    }
  }

  /// One line saying what of the site every message carries, read as it would be sent now.
  private String summary() {
    try {
      var text = context.get();
      int start = text.indexOf('\n');
      var tree = Json.object(Json.parse(start < 0 ? text : text.substring(start + 1)));
      var parts = new ArrayList<String>();
      if (tree.get("selection") instanceof String selected && !selected.isBlank())
        parts.add("selected " + selected);
      if (tree.get("openFile") instanceof String open && !open.isBlank())
        parts.add("open file " + open);
      if (tree.get("findings") instanceof List<?> findings && !findings.isEmpty())
        parts.add(findings.size() == 1 ? "1 finding" : findings.size() + " findings");
      return "Sent with every message: site details"
          + (parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")");
    } catch (RuntimeException unreadable) {
      return "Sent with every message: site details";
    }
  }

  /// Offers the notes to attach.
  void attachMenu(JComponent invoker, Annotation selected, Consumer<Annotation> attach) {
    var menu = new JPopupMenu();
    menu.getAccessibleContext().setAccessibleName("Attach");
    var all = notes.get();
    if (all.isEmpty()) menu.add("No notes in this site yet").setEnabled(false);
    for (var note : all) {
      var item = menu.add(label(note) + (isAttached(note) ? " (attached)" : ""));
      item.setEnabled(!isAttached(note));
      if (selected != null && selected.id().equals(note.id())) item.setSelected(true);
      item.addActionListener(event -> attach.accept(note));
    }
    menu.show(invoker, 0, invoker.getHeight());
  }

  /// A note's name in the draft, by where it is, and then by what it is about.
  static String label(Annotation note) {
    return note.at()
        .map(at -> "Note at " + at.x() + ", " + at.y() + ", " + at.z())
        .or(() -> note.box().map(box -> "Note in " + box.copyRange()))
        .or(() -> note.element().map(name -> "Note on " + name))
        .orElse("Note " + note.id());
  }

  /// One attachment: what it is, exactly what will be sent for it, and whether it still holds.
  private final class Chip extends StudioPanel {
    private Attached attached;
    // The note's file as the draft last read it. It starts as the attached stamp, so a fresh
    // attachment is current until a read of the disk says otherwise.
    private Optional<FileStamp> onDisk;
    // True while the attach or refresh read of the note's file has not landed. A newer request
    // gets a higher number, so an older answer can tell it is out of date.
    private boolean pending;
    private long request;
    private final JLabel title = Ui.label("", "text-primary");
    private final Prose words = Prose.small("", "text-secondary");
    private final Prose problem = Prose.small("", "warning-text");
    private final JButton refreshButton = Buttons.secondary("Refresh", Buttons.Height.COMPACT);
    private final JButton removeButton;
    private Freshness shown;

    Chip(Attached attached) {
      super(new BorderLayout(0, StudioTheme.px("space-2")));
      hold(attached);
      int pad = StudioTheme.px("space-6");
      setName("agentAttachment:" + attached.note().id());
      StudioTheme.bg(this, "surface-selected");
      setOpaque(true);
      setBorder(Ui.pad(pad, pad, pad, pad));
      title.setIcon(Icons.get("annotation"));
      title.setName("attachedAnnotation");
      removeButton = Buttons.quiet(Icons.get("close"), "Remove " + label(attached.note()));
      removeButton.setName("agentRemoveAttachment");
      removeButton.setToolTipText("Remove from this message");
      removeButton.addActionListener(event -> AgentDraft.this.remove(attached().note().id()));
      refreshButton.setName("agentRefreshAttachment");
      refreshButton.getAccessibleContext().setAccessibleName("Refresh " + label(attached.note()));
      refreshButton.addActionListener(event -> AgentDraft.this.refresh(attached().note().id()));
      refreshButton.setVisible(false);
      problem.setName("agentAttachmentProblem");
      problem.setVisible(false);
      var top = new StudioPanel(new BorderLayout(pad, 0));
      top.setOpaque(false);
      top.add(title, BorderLayout.CENTER);
      top.add(Ui.row(pad, refreshButton, removeButton), BorderLayout.EAST);
      var below = Ui.stack(StudioTheme.px("space-2"), words, problem);
      add(top, BorderLayout.NORTH);
      add(below, BorderLayout.CENTER);
      show(Freshness.CURRENT);
    }

    private Attached attached() {
      return attached;
    }

    private void hold(Attached now) {
      attached = now;
      onDisk = now.file();
    }

    void allow(boolean on) {
      removeButton.setEnabled(on);
      refreshButton.setEnabled(on);
    }

    void show(Freshness now) {
      var note = attached.note();
      var said = AnnotationsPanel.copyText(note);
      if (!said.equals(words.getText())) words.setText(said);
      var name = label(note);
      if (!name.equals(title.getText())) title.setText(name);
      setToolTipText(said);
      if (now == shown) return;
      shown = now;
      problem.setText(now.says());
      problem.setVisible(now != Freshness.CURRENT);
      refreshButton.setVisible(now != Freshness.CURRENT && now != Freshness.NOTE_REMOVED);
      refreshButton.setEnabled(!locked);
      revalidate();
    }
  }

  /// The multi-line field. It grows with its text from two lines to eight, then scrolls.
  private static final class DraftField extends JTextArea {
    private static final int MIN_ROWS = 2;
    private static final int MAX_ROWS = 8;

    DraftField() {
      super(MIN_ROWS, 0);
      setBorder(null);
      setMargin(new Insets(0, 0, 0, 0));
      setLineWrap(true);
      setWrapStyleWord(true);
      setFont(StudioTheme.font("ui-body"));
      StudioTheme.bg(this, "surface-editor");
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      int row = getRowHeight();
      int wanted = getPreferredSize().height;
      return new Dimension(
          super.getPreferredScrollableViewportSize().width,
          Math.max(MIN_ROWS * row, Math.min(MAX_ROWS * row, wanted)));
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (getDocument().getLength() != 0) return;
      graphics.setColor(StudioTheme.color("text-muted"));
      graphics.setFont(getFont());
      graphics.drawString("Ask about this site…", 0, graphics.getFontMetrics().getAscent());
    }
  }

  private void edited() {
    scroll.revalidate();
    changed.run();
  }
}
