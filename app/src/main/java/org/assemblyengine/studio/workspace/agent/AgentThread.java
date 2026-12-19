package org.assemblyengine.studio.workspace.agent;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.ComponentOrientation;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import javax.swing.border.Border;
import javax.swing.text.View;
import org.assemblyengine.studio.agent.AgentFields;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.MarkdownPane;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The conversation with an agent, as rows. The call id, not adjacency in the event stream, owns
/// its row and permission request.
///
/// The agent decides how many rows there are, so their number is bounded ([AgentLimits]): a turn
/// that changes speaker with every part stops getting a row for each, a turn's tool calls past a
/// limit are counted in one row, and the oldest rows of a long conversation fold into one row that
/// counts them. Nothing is left out without a row saying so.
///
/// An agent's words are always drawn the same way, in a tinted block behind a line down its left
/// edge ([#agents]), and Studio's own words never are. So whatever an agent writes, where it sits
/// says whose words they are.
final class AgentThread extends StudioPanel {
  static final String RUN_ON =
      "This turn has many parts. The rest of what the agent says in it is together here.";

  private final JPanel rows = Ui.column(0);
  private final Map<String, CallRow> calls = new LinkedHashMap<>();
  private final Consumer<RuntimeException> failure;
  private final Supplier<Path> site;
  private final Runnable changed;
  private final AgentDiffs diffs = new AgentDiffs();
  // The run of calls the next call joins, until the agent or the builder says something.
  private AgentActivity activity;
  // Files this turn's calls edited, as the agent named them, and the summary the turn ended with.
  private final LinkedHashSet<String> edited = new LinkedHashSet<>();
  private AgentTurnSummary summary;
  private AgentText message;
  private AgentMarkdown reply;
  private String speaker = "";
  // Rows of this turn that speak, and whether the turn has had as many as get a row each.
  private int turnMessages;
  private boolean runOn;
  private int turnCalls;
  private int moreCalls;
  private JLabel moreCallsRow;
  // Rows folded away from the start of the conversation, and the row that counts them.
  private int folded;
  private final JLabel earlier = Ui.small("", "text-secondary");
  private final int gap = StudioTheme.px("space-6");
  // What a connected agent's pane says before the first turn, so it is never an empty box.
  private final Prose hint =
      Prose.small(
          "Ask the agent to change a design file. Studio takes a checkpoint first, so you can keep or undo what it does.",
          "text-secondary");

  /// @param site the site's folder when asked, so a row names a file in it as the site does
  /// @param changed runs after a row changes what it shows on its own: a reply laid out a moment
  ///   after its parts came, or a write that has been compared
  AgentThread(Consumer<RuntimeException> failure, Supplier<Path> site, Runnable changed) {
    super(new BorderLayout());
    this.failure = failure;
    this.site = site;
    this.changed =
        () -> {
          rows.revalidate();
          changed.run();
        };
    setOpaque(false);
    hint.setName("agentThreadHint");
    earlier.setName("agentEarlierRows");
    earlier.setBorder(Ui.pad(0, 0, StudioTheme.px("space-12"), 0));
    add(rows, BorderLayout.NORTH);
    add(hint, BorderLayout.CENTER);
    getAccessibleContext().setAccessibleName("Turn transcript");
  }

  void nextTurn() {
    calls.clear();
    activity = null;
    endMessage();
    turnMessages = 0;
    runOn = false;
    turnCalls = 0;
    moreCalls = 0;
    moreCallsRow = null;
  }

  /// How many rows the conversation has now.
  int rowCount() {
    return rows.getComponentCount();
  }

  /// Lays out whatever of the open message has arrived, as when its turn ends.
  void settle() {
    if (message != null) message.flush();
    if (reply != null) reply.flush();
  }

  void close() {
    endMessage();
    diffs.close();
  }

  private void endMessage() {
    if (message != null) {
      message.flush();
      message.close();
      message = null;
    }
    if (reply != null) {
      reply.flush();
      reply.close();
      reply = null;
    }
    speaker = "";
  }

  /// Shows the builder's own message, exactly as typed.
  void said(String role, String words) {
    endMessage();
    activity = null;
    edited.clear();
    if (summary != null) summary.supersede();
    summary = null;
    speaker = role;
    var plain = area("", "ui-body", false);
    message = new AgentText(plain, failure, changed);
    // The builder's own words sit in a tinted block of their own, apart from the agent's.
    var block = new StudioPanel(new BorderLayout());
    block.setName("builderWords");
    StudioTheme.bg(block, "surface-selected");
    int pad = StudioTheme.px("space-6");
    block.setBorder(Ui.pad(pad, pad, pad, pad));
    block.add(plain);
    var turn = Ui.column(gap, Ui.title(role), block);
    turn.setBorder(Ui.pad(0, 0, StudioTheme.px("space-12"), 0));
    addRow(new MessageRow(role, turn));
    message.append(words);
  }

  /// Adds to what the agent is saying as `role`, or starts a row for it.
  ///
  /// @param role Studio's name for the speaker
  void text(String role, AgentSaid chunk) {
    if (reply == null || !runOn && !speaker.equals(role)) {
      endMessage();
      activity = null;
      speaker = role;
      // A turn that has had its rows gets one more, which takes whatever the agent says next
      // as whichever speaker: the agent cannot add a row with every character.
      runOn = turnMessages >= AgentLimits.TURN_MESSAGES;
      turnMessages++;
      var pane = new MarkdownPane();
      pane.setName("agentReply");
      pane.setSlantStrong(true);
      reply = new AgentMarkdown(pane, failure, changed);
      var title = Ui.title(runOn ? "Agent" : role);
      title.setName("agentSpeaker");
      var turn =
          runOn
              ? Ui.column(gap, title, runOnNote(), agents(pane))
              : Ui.column(gap, title, agents(pane));
      turn.setBorder(Ui.pad(0, 0, StudioTheme.px("space-12"), 0));
      addRow(new MessageRow(runOn ? "Agent" : role, turn));
    }
    reply.append(chunk);
  }

  /// Moves focus to the message before or after the one that has it, or to the last or first when
  /// none has it, and brings it into view. Studio's notes and tool calls are skipped: they are not
  /// something a person said.
  ///
  /// @param step -1 for the previous message, 1 for the next
  /// @return whether a message took focus
  boolean moveMessage(int step) {
    var messages = messageRows();
    int at = focusedMessage(messages);
    if (messages.isEmpty()) return false;
    int to = at < 0 ? (step < 0 ? messages.size() - 1 : 0) : at + step;
    if (to < 0 || to >= messages.size()) return false;
    var target = messages.get(to);
    target.requestFocusInWindow();
    target.scrollRectToVisible(new Rectangle(target.getSize()));
    return true;
  }

  private List<MessageRow> messageRows() {
    var messages = new ArrayList<MessageRow>();
    for (var row : rows.getComponents())
      if (row instanceof MessageRow message) messages.add(message);
    return messages;
  }

  private static int focusedMessage(List<MessageRow> messages) {
    for (int i = 0; i < messages.size(); i++) if (messages.get(i).isFocusOwner()) return i;
    return -1;
  }

  /// Why a move between messages cannot happen, or null when it can.
  String messageMoveReason(int step) {
    var messages = messageRows();
    int at = focusedMessage(messages);
    if (messages.isEmpty()) return "The conversation has no messages yet.";
    if (at < 0) return null;
    if (step < 0) return at == 0 ? "This is the first message." : null;
    return at == messages.size() - 1 ? "This is the last message." : null;
  }

  /// One message of the conversation, which a keyboard can reach and which shows a ring while it
  /// has focus.
  private static final class MessageRow extends StudioPanel {
    MessageRow(String role, JComponent content) {
      super(new BorderLayout());
      setOpaque(false);
      add(content);
      setFocusable(true);
      getAccessibleContext().setAccessibleName("Message from " + role);
      addFocusListener(
          new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
              repaint();
            }

            @Override
            public void focusLost(FocusEvent event) {
              repaint();
            }
          });
    }

    @Override
    public void paint(Graphics graphics) {
      super.paint(graphics);
      if (!isFocusOwner()) return;
      var ring = (Graphics2D) graphics.create();
      try {
        int width = StudioTheme.px("space-2");
        ring.setColor(StudioTheme.color("focus-ring"));
        ring.setStroke(new BasicStroke(width));
        ring.drawRect(width / 2, width / 2, getWidth() - width, getHeight() - width);
      } finally {
        ring.dispose();
      }
    }
  }

  private static JComponent runOnNote() {
    var note = Prose.small(RUN_ON, "text-secondary");
    note.setName("agentRunOn");
    return note;
  }

  /// Sets an agent's words in a tinted block behind a line down its left edge.
  ///
  /// Nothing of Studio's own is drawn this way and nothing an agent writes can draw it or get out
  /// of it, so whatever the words say, and however much they are made to look like a turn of the
  /// builder's or a request from Studio, where they sit says whose words they are.
  static JComponent agents(JComponent words) {
    var block = new StudioPanel(new BorderLayout());
    block.setName("agentWords");
    StudioTheme.bg(block, "surface-raised");
    int pad = StudioTheme.px("space-4");
    block.setBorder(
        BorderFactory.createCompoundBorder(
            new GutterLine(), Ui.pad(pad, StudioTheme.px("space-8"), pad, pad)));
    block.add(words);
    return block;
  }

  /// One line of an agent's words, in code mode, for the heading of a row. It is never read as
  /// markup, whatever it starts with.
  static JLabel agentLine(String shown) {
    var line = new JLabel(shown);
    line.putClientProperty("html.disable", Boolean.TRUE);
    line.setFont(StudioTheme.font("code-small"));
    StudioTheme.fg(line, "text-primary");
    line.setComponentOrientation(ComponentOrientation.LEFT_TO_RIGHT);
    return line;
  }

  /// The line down the left of an agent's words, in the color of a control's border so it shows on
  /// the pane in every theme. The color is read when it paints, so it follows the theme.
  private static final class GutterLine implements Border {
    @Override
    public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) {
      g.setColor(StudioTheme.color("border-control"));
      g.fillRect(x, y, StudioTheme.px("stroke-focus"), height);
    }

    @Override
    public Insets getBorderInsets(Component c) {
      return new Insets(0, StudioTheme.px("stroke-focus"), 0, 0);
    }

    @Override
    public boolean isBorderOpaque() {
      return false;
    }
  }

  /// Marks where a new session starts under an earlier one's rows, in Studio's own words. The rows
  /// above stay to be read, and a new agent process has seen none of them.
  ///
  /// @return whether there were rows to mark off
  boolean divide(String says) {
    nextTurn();
    if (rows.getComponentCount() == 0) return false;
    var line = Prose.small(says, "text-secondary");
    line.setName("agentNewConversation");
    var divider = new StudioPanel(new BorderLayout());
    divider.setOpaque(false);
    divider.setBorder(
        BorderFactory.createCompoundBorder(
            Ui.pad(StudioTheme.px("space-8"), 0, StudioTheme.px("space-12"), 0),
            BorderFactory.createCompoundBorder(
                Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0),
                Ui.pad(StudioTheme.px("space-8"), 0, 0, 0))));
    divider.add(line);
    addRow(divider);
    return true;
  }

  /// A note in Studio's own words between the rows, about the session rather than a turn of it.
  void note(String name, String says) {
    nextTurn();
    var line = Prose.small(says, "text-secondary");
    line.setName(name);
    var row = new StudioPanel(new BorderLayout());
    row.setOpaque(false);
    row.setBorder(Ui.pad(0, 0, StudioTheme.px("space-12"), 0));
    row.add(line);
    addRow(row);
  }

  void attachment(String label) {
    var context = Ui.small(label, "text-secondary");
    context.setIcon(Icons.get("annotation"));
    addRow(context);
  }

  /// A mark that Studio sent `label`'s text with the message above, so the builder can see what the
  /// agent was told besides their words.
  void sent(String label) {
    var context = Ui.small(label, "text-secondary");
    context.setName("agentSentInstructions");
    context.setIcon(Icons.get("info"));
    addRow(context);
  }

  /// The row of `tool`, with what this message says of the call merged into it. A turn's calls past
  /// [AgentLimits#TURN_CALLS] get no row and are counted in one: this then answers null.
  CallRow call(ToolCall tool) {
    var row = calls.get(tool.id());
    if (row == null && turnCalls >= AgentLimits.TURN_CALLS) {
      moreCalls++;
      if (moreCallsRow == null) {
        endMessage();
        moreCallsRow = Ui.small("", "text-secondary");
        moreCallsRow.setName("agentMoreCalls");
        moreCallsRow.setBorder(Ui.pad(gap, 0, gap, 0));
        addRow(moreCallsRow);
      }
      moreCallsRow.setText(
          moreCalls == 1
              ? "1 more tool call or update in this turn has no row."
              : String.format(
                  "%,d more tool calls or updates in this turn have no row.", moreCalls));
      return null;
    }
    return callFor(tool);
  }

  /// The row of `tool`, made whatever the turn's count: a request for permission always has a row
  /// to be answered in.
  CallRow callFor(ToolCall tool) {
    var row = calls.get(tool.id());
    if (row == null) {
      endMessage();
      turnCalls++;
      row = new CallRow(tool.id());
      calls.put(tool.id(), row);
      if (activity == null || activity.getParent() != rows) {
        activity = new AgentActivity(site);
        addRow(activity);
      }
      row.group = activity;
      activity.add(row);
      var helper = helperOf(tool);
      if (helper == null) addRow(row);
      else {
        row.under = helper.id;
        addRow(row, afterHelped(helper));
      }
    }
    row.update(tool);
    noteEdits(row);
    shed(row);
    return row;
  }

  /// Remembers the files a finished edit named, for the summary the turn ends with.
  private void noteEdits(CallRow row) {
    var fields = row.latest();
    var kind = AgentToolText.kind(fields);
    boolean edits =
        kind == AgentToolText.Kind.WRITE
            || kind == AgentToolText.Kind.DELETE
            || kind == AgentToolText.Kind.MOVE;
    if (edits && "completed".equals(AgentToolText.status(fields)))
      for (var file : AgentToolText.files(fields, site.get()))
        edited.add(file.codeLine(AgentLimits.TITLE));
  }

  /// Ends the turn with a summary of what it edited and what review still has to decide, or with
  /// nothing when it did neither.
  ///
  /// @param notice what review says is outstanding, or an empty text
  /// @param blocked why review cannot open now, or null
  /// @param simulated a line saying the files are only part of a recording, or an empty text
  void summarize(String notice, String blocked, String simulated, Runnable review) {
    if (summary != null) {
      summary.review(notice, blocked);
      return;
    }
    if (edited.isEmpty() && notice.isEmpty()) return;
    summary = new AgentTurnSummary(List.copyOf(edited), simulated, review);
    summary.review(notice, blocked);
    addRow(summary);
  }

  /// The summary the latest turn ended with, if it has one.
  AgentTurnSummary summary() {
    return summary;
  }

  /// How many characters of the agent's the calls of the conversation hold in their fields.
  long callCharacters() {
    long sum = 0;
    for (var row : rows.getComponents()) if (row instanceof CallRow call) sum += call.characters();
    return sum;
  }

  /// Keeps the calls of the conversation within [AgentLimits#CALLS] characters. Past it the oldest
  /// calls give up their long texts and say so. A call that waits for the builder's answer keeps
  /// all of its text, since that is what the answer is to, and so does `current`, the one just
  /// heard from.
  private void shed(CallRow current) {
    long held = callCharacters();
    if (held <= AgentLimits.CALLS) return;
    for (var row : rows.getComponents()) {
      if (held <= AgentLimits.CALLS) break;
      if (!(row instanceof CallRow call) || call == current || call.waits()) continue;
      long before = call.characters();
      call.shed();
      held -= before - call.characters();
    }
  }

  /// A block for the writes of a call, each under its file ([AgentWrites]).
  AgentWrites writes(String name, String says, int lines, int linesOfMany) {
    return new AgentWrites(name, says, diffs, site, lines, linesOfMany);
  }

  /// The row of a call this turn has already shown, or null.
  CallRow row(String id) {
    return calls.get(id);
  }

  /// The helper agent's row a call was made under, when the call names one that is shown. A call
  /// that names another or one no longer shown is the agent's own, as far as the transcript can
  /// tell, and is not set in.
  private CallRow helperOf(ToolCall tool) {
    var parent = AgentToolText.parent(tool.fields()).map(calls::get).orElse(null);
    return parent != null
            && parent.getParent() == rows
            && AgentToolText.kind(parent.fields) == AgentToolText.Kind.HELPER
        ? parent
        : null;
  }

  /// Where a helper's next call goes: under the helper's row and the calls already under it, so its
  /// calls read together even when the agent's own arrive between them.
  private int afterHelped(CallRow helper) {
    int at = Arrays.asList(rows.getComponents()).indexOf(helper) + 1;
    while (at < rows.getComponentCount()
        && rows.getComponent(at) instanceof CallRow next
        && helper.id.equals(next.under)) at++;
    return at;
  }

  private void addRow(JComponent row) {
    addRow(row, -1);
  }

  private void addRow(JComponent row, int at) {
    row.setAlignmentX(LEFT_ALIGNMENT);
    rows.add(row, at);
    hint.setVisible(false);
    fold();
    rows.revalidate();
    rows.repaint();
  }

  /// Folds the oldest rows into the row that counts them, until the conversation is within
  /// [AgentLimits#ROWS]. A row that waits for the builder's answer is never folded.
  private void fold() {
    int first = earlier.getParent() == rows ? 1 : 0;
    int at = first;
    while (rows.getComponentCount() - first > AgentLimits.ROWS
        && at < rows.getComponentCount() - 1) {
      var oldest = rows.getComponent(at);
      if (oldest instanceof CallRow call) {
        if (call.decision.getComponentCount() > 0) {
          at++;
          continue;
        }
        calls.remove(call.id, call);
      }
      rows.remove(at);
      folded++;
    }
    if (folded == 0) return;
    earlier.setText(
        folded == 1
            ? "1 earlier row is not shown."
            : String.format("%,d earlier rows are not shown.", folded));
    if (earlier.getParent() != rows) {
      earlier.setAlignmentX(LEFT_ALIGNMENT);
      rows.add(earlier, 0);
    }
  }

  private JTextArea area(String text, String font) {
    return area(text, font, true);
  }

  private JTextArea area(String text, String font, boolean hangs) {
    var body =
        new AgentCode(hangs) {
          @Override
          public Dimension getPreferredSize() {
            int width = getWidth();
            if (width <= 0 && getParent() != null) width = getParent().getWidth();
            if (width <= 0) width = AgentThread.this.getWidth();
            if (width <= 0 || getUI() == null) return super.getPreferredSize();
            var view = getUI().getRootView(this);
            view.setSize(width, Float.MAX_VALUE);
            return new Dimension(width, (int) Math.ceil(view.getPreferredSpan(View.Y_AXIS)));
          }
        };
    body.setText(text);
    body.setFocusable(false);
    body.setFont(StudioTheme.font(font));
    return body;
  }

  final class CallRow extends StudioPanel {
    final String id;
    // What the row shows of the call. While a request for the call waits for an answer this
    // stays as it was asked, and what the agent sends after is kept in `held`.
    AgentFields fields = AgentFields.none();
    private AgentFields held;
    // Whether the call is a sandboxed command's request to reach a host, which once named stays.
    private boolean network;
    // Studio's word for the call, on the control that opens the row.
    final JToggleButton title = Buttons.quietToggle("", Buttons.Height.COMPACT);
    // What the agent says the call acts on, drawn as the agent's.
    final JLabel subject = agentLine("");
    private final JComponent subjectBlock = agents(subject);
    final JLabel state = Ui.small("", "text-secondary");
    final JTextArea command = area("", "code-small");
    final JTextArea detail = area("", "code-small");
    // The lines a write changes. A whole new file scrolls here and does not bury the transcript.
    final AgentWrites changes = writes("agentToolChanges", "Lines the tool writes", 12, 5);
    // Said under a call whose long texts were given up to keep the conversation in memory.
    final Prose shedNote =
        Prose.small(
            "Studio no longer keeps the long texts of this call. They were dropped to keep the"
                + " conversation within memory.",
            "text-secondary");
    private boolean shed;
    // Said under a helper agent's row: it is not a call Studio asks about, but its calls are.
    final Prose helperNote = Prose.small(AgentToolText.HELPER_PERMISSIONS, "text-secondary");
    // The id of the helper agent's row the call was made under, or null for the agent's own.
    String under;
    // Whether the row is drawn set in.
    private boolean helped;
    // The fields the writes under the row are shown from, or null when none are shown.
    private AgentFields changesOf;
    final JTextArea raw = area("", "code-small");
    private final Disclosure rawDetails =
        new Disclosure("Details", "agentToolRawDetails", rawContent());
    final JPanel decision = new StudioPanel(new BorderLayout());
    // What Studio did with a request it would not show, said under the row for as long as it is.
    final Prose refusal = Prose.small("", "danger-text");
    String outcome;
    // The run of calls the row is summarized in.
    AgentActivity group;

    CallRow(String id) {
      super(new BorderLayout());
      this.id = id;
      setOpaque(false);
      setName("agentCall:" + id);
      var header = new StudioPanel(new BorderLayout(gap, 0));
      header.setOpaque(false);
      header.add(title, BorderLayout.WEST);
      header.add(subjectBlock, BorderLayout.CENTER);
      header.add(state, BorderLayout.EAST);
      subject.setName("agentCallSubject");
      title.setHorizontalAlignment(SwingConstants.LEADING);
      title.setIcon(Icons.get("chevron-right"));
      title.setSelectedIcon(Icons.get("chevron-down"));
      title.addActionListener(e -> refreshDetails());
      title.setToolTipText("Show or hide tool details");
      command.setVisible(false);
      detail.setVisible(false);
      changes.setVisible(false);
      rawDetails.setVisible(false);
      refusal.setName("agentCallRefused");
      refusal.setVisible(false);
      shedNote.setName("agentCallShed");
      shedNote.setVisible(false);
      helperNote.setName("agentHelperNote");
      helperNote.setVisible(false);
      rawDetails.toggle().addActionListener(e -> refreshDetails());
      decision.setOpaque(false);
      setBorder(Ui.pad(gap, 0, gap, 0));
      add(
          Ui.column(
              0,
              header,
              refusal,
              helperNote,
              shedNote,
              command,
              changes,
              detail,
              rawDetails,
              decision));
    }

    private JPanel rawContent() {
      raw.setFocusable(true);
      var copy = Buttons.secondary("Copy", Buttons.Height.COMPACT);
      copy.setActionCommand("edit.copy");
      copy.getAccessibleContext().setAccessibleName("Copy tool details");
      // The copy is of what the row shows, with every hidden character written as its code.
      copy.addActionListener(event -> {
        raw.selectAll();
        raw.copy();
      });
      return Ui.column(StudioTheme.px("space-4"), raw, Ui.row(0, copy));
    }

    /// How many characters of the agent's this call holds, shown and held.
    long characters() {
      return fields.characters() + (held != null && held != fields ? held.characters() : 0);
    }

    /// Whether the call waits for the builder's answer, and so keeps all of its text.
    boolean waits() {
      return held != null || decision.getComponentCount() > 0;
    }

    /// Gives up the call's long texts. Never asked of a call that waits for an answer.
    void shed() {
      fields = fields.shed();
      shed = true;
      render();
    }

    /// Keeps the row as it is from now on, for a request that is shown from it.
    void hold() {
      if (held == null) held = fields;
    }

    /// Whether the agent has changed what the call asks for since the row was held.
    boolean changedWhileHeld() {
      return held != null && !held.asksTheSameAs(fields);
    }

    /// The call as the agent has it now, whatever the row is held at.
    AgentFields latest() {
      return held != null ? held : fields;
    }

    /// Shows what the agent sent while the row was held.
    void release() {
      if (held == null) return;
      fields = held;
      held = null;
      render();
    }

    void update(ToolCall tool) {
      network |= AgentToolText.network(tool);
      var next = (held != null ? held : fields).merged(tool.fields()).titled(tool.title());
      var status = AgentToolText.status(next);
      if (status.equals("completed") || status.equals("failed")) outcome = null;
      if (held != null) {
        held = next;
        return;
      }
      fields = next;
      render();
    }

    private void render() {
      // A helper agent's calls arrive between the agent's own, so each is set in under the helper
      // that made it, with the gutter its words have, to read as the helper's.
      boolean nested = under != null;
      if (nested != helped) {
        helped = nested;
        setBorder(
            nested
                ? BorderFactory.createCompoundBorder(
                    Ui.pad(gap, StudioTheme.px("space-16"), gap, 0),
                    BorderFactory.createCompoundBorder(
                        new GutterLine(), Ui.pad(0, StudioTheme.px("space-8"), 0, 0)))
                : Ui.pad(gap, 0, gap, 0));
      }
      // A call that names several files shows them all, each on its line.
      var files = AgentToolText.files(fields, site.get());
      var acted = new StringBuilder();
      if (!AgentToolText.command(fields) && files.size() > 1)
        for (var file : files)
          acted.append(acted.isEmpty() ? "" : "\n").append(file.codeLine(AgentLimits.TITLE));
      else acted.append(AgentToolText.subject(fields, site.get()).map(AgentSaid::code).orElse(""));
      command.setText(acted.toString());
      if (changesOf != fields) {
        // The writes shown were of the call as it was. They go, and come back when it is opened.
        changesOf = null;
        changes.set(List.of(), () -> {});
      }
      refreshDetails();
      status();
    }

    /// Shows the writes of the call as it stands. Only an open row does: comparing the writes of
    /// every call, read or not, is work an agent could ask for without end.
    private void showChanges() {
      var shown = fields;
      changesOf = shown;
      changes.set(
          AgentToolText.changes(shown),
          () -> {
            if (fields == shown && changesOf == shown) {
              showChanges();
              refreshDetails();
              changed.run();
            }
          });
    }

    void refreshDetails() {
      boolean pending = decision.getComponentCount() > 0;
      // The row says what ran: Studio's word for the call, and beside it, as the agent's, the
      // command of a shell call or the file of a read or a write. A long one is cut here and
      // whole in the text under the row.
      var row = AgentToolText.row(fields, site.get(), network);
      title.setText(row.studio());
      title.getAccessibleContext().setAccessibleName(row.spoken());
      subject.setText(row.agents());
      subjectBlock.setVisible(!row.agents().isEmpty());
      boolean expanded = title.isSelected();
      boolean showCall = expanded && !pending;
      command.setVisible(showCall && !command.getText().isBlank());
      if (showCall && changesOf != fields) showChanges();
      changes.setVisible(showCall && !changes.isEmpty());
      shedNote.setVisible(expanded && shed);
      helperNote.setVisible(showCall && AgentToolText.kind(fields) == AgentToolText.Kind.HELPER);
      if (expanded) detail.setText(diagnostics(row.agents(), showCall));
      detail.setVisible(expanded && !detail.getText().isBlank());
      rawDetails.setVisible(showCall);
      if (showCall && rawDetails.toggle().isSelected()) raw.setText(fields.json().code());
      revalidate();
    }

    private String diagnostics(String subject, boolean showTitle) {
      var text = new StringBuilder();
      var said = AgentToolText.title(fields).code();
      if (showTitle && !said.isBlank() && !subject.contains(said) && !saysCommand(said))
        text.append(said);
      for (var more : List.of(AgentToolText.notes(fields), AgentToolText.output(fields))) {
        if (more.isBlank()) continue;
        if (!text.isEmpty()) text.append('\n');
        text.append(more.code());
      }
      return text.toString();
    }

    /// Whether the agent's title is only the command again, as some agents write it in backticks.
    private boolean saysCommand(String said) {
      var shown = command.getText().strip();
      var words = said.strip();
      if (words.startsWith("`") && words.endsWith("`") && words.length() > 1)
        words = words.substring(1, words.length() - 1);
      return !shown.isEmpty() && words.equals(shown);
    }

    /// Whether the row must stay visible when its run is collapsed: a call that waits for the
    /// builder, that failed, or that the builder has decided on.
    boolean needsAttention() {
      return waits() || outcome != null || "failed".equals(AgentToolText.status(latest()));
    }

    void status() {
      if (group != null) group.refresh();
      state.setText(
          decision.getComponentCount() > 0
              ? "Waiting for you"
              : outcome != null
                  ? outcome
                  : switch (AgentToolText.status(fields)) {
                    case "completed" -> "Completed";
                    case "in_progress" -> "Working";
                    case "failed" -> "Failed";
                    default -> "Waiting";
                  });
    }
  }
}
