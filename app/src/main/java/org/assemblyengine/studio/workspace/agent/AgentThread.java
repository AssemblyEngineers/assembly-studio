package org.assemblyengine.studio.workspace.agent;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.ComponentOrientation;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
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
import org.jspecify.annotations.Nullable;

/// The conversation with an agent, as rows. The call id, not adjacency in the event stream, owns
/// its row and permission request.
///
/// The agent decides how many rows there are, so their number is bounded ([AgentLimits]): a turn
/// that changes speaker with every part stops getting a row for each, a turn's tool calls past a
/// limit are counted in one row, and the oldest rows of a long conversation fold into one row that
/// counts them. Nothing is left out without a row saying so.
///
/// Each turn is the builder's message with the agent's work under it as steps on a rail
/// ([AgentStep]). An agent's words are always a step with an accent dot, and Studio's own words are
/// never drawn with one, so whatever an agent writes, where it sits says whose words they are.
final class AgentThread extends StudioPanel {
  static final String RUN_ON =
      "This turn has many parts. The rest of what the agent says in it is together here.";

  private final JPanel rows = Ui.column(0);
  private final TranscriptMenu menu = new TranscriptMenu();
  private final Map<String, CallRow> calls = new LinkedHashMap<>();
  private final Consumer<RuntimeException> failure;
  private final Supplier<Path> site;
  private final Runnable changed;
  private final AgentDiffs diffs = new AgentDiffs();
  // The run of calls the next call joins, until the agent or the builder says something.
  private @Nullable AgentActivity activity;
  // The call heard from last, whose command the turn's last step shows while it runs.
  private @Nullable CallRow lastCall;
  // The last step of a running turn, and what it was last told, so a call that changes can say it
  // again.
  private final AgentTurnState state = new AgentTurnState();
  private AgentTurnState.@Nullable Phase phase;
  private String says = "";
  // Files this turn's calls edited, as the agent named them, and the summary the turn ended with.
  private final LinkedHashSet<String> edited = new LinkedHashSet<>();
  private @Nullable AgentTurnSummary summary;
  private @Nullable AgentText message;
  private @Nullable AgentMarkdown reply;
  private String speaker = "";
  // Rows of this turn that speak, and whether the turn has had as many as get a row each.
  private int turnMessages;
  private boolean runOn;
  private int turnCalls;
  private int moreCalls;
  private @Nullable JLabel moreCallsRow;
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
    lastCall = null;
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
    plain.setName("builderWords");
    // The plain smoothing the rest of Studio's painted text uses, so the builder's words are not
    // drawn heavier than the replies under them.
    plain.putClientProperty(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    message = new AgentText(plain, failure, changed);
    // The builder's words stand under a small label, with no box and no rail: the rail is the
    // agent's.
    var label = Ui.small(role, "text-muted");
    label.setName("builderSpeaker");
    var turn = Ui.column(StudioTheme.px("space-2"), label, plain);
    turn.setBorder(Ui.pad(StudioTheme.px("space-12"), 0, StudioTheme.px("space-4"), 0));
    addRow(new MessageRow(role, turn, plain));
    message.append(words);
  }

  /// Adds to what the agent is saying as `role`, or starts a step for it.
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
      var step = new Reply(runOn ? "Agent" : role, pane);
      step.dot();
      // Words that are not the agent's plain reply say so above them: its thinking, and what it
      // sent as if the builder had written it.
      var heading = runOn || role.equals("Agent") ? null : Ui.small(role, "text-muted");
      if (heading != null) heading.setName("agentSpeaker");
      var note = runOn ? runOnNote() : null;
      var first = heading != null ? heading : note != null ? note : pane;
      step.content(first == pane ? pane : Ui.stack(gap, nonNull(heading, note, pane)), first);
      addRow(step);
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

  private List<JComponent> messageRows() {
    var messages = new ArrayList<JComponent>();
    for (var row : rows.getComponents())
      if (row instanceof MessageRow || row instanceof Reply) messages.add((JComponent) row);
    return messages;
  }

  private static int focusedMessage(List<JComponent> messages) {
    for (int i = 0; i < messages.size(); i++) if (messages.get(i).isFocusOwner()) return i;
    return -1;
  }

  /// Why a move between messages cannot happen, or null when it can.
  @Nullable String messageMoveReason(int step) {
    var messages = messageRows();
    int at = focusedMessage(messages);
    if (messages.isEmpty()) return "The conversation has no messages yet.";
    if (at < 0) return null;
    if (step < 0) return at == 0 ? "This is the first message." : null;
    return at == messages.size() - 1 ? "This is the last message." : null;
  }

  /// Lets the pane open the menu of a row, which a right click or the keyboard asks for.
  void onRowMenu(TranscriptMenu.Opener opener) {
    menu.onOpen(opener);
  }

  /// The row the transcript's commands act on, or null when none is named or it has folded away.
  private @Nullable JComponent target() {
    var row = menu.target();
    return row != null && row.getParent() == rows ? row : null;
  }

  /// The words of a message row, as it shows them, or null for a row that is not a message. The
  /// agent's words are the Markdown it sent, with its hidden characters written as their codes.
  static @Nullable String messageText(@Nullable Component row) {
    if (row instanceof MessageRow message) return message.words.getText();
    if (row instanceof Reply reply) return reply.words.markdown();
    return null;
  }

  /// The command a call row shows, or null for a row that ran no command.
  static @Nullable String commandText(@Nullable Component row) {
    return row instanceof CallRow call ? call.commandText() : null;
  }

  /// The message the transcript's commands act on, or null.
  @Nullable String targetMessage() {
    return messageText(target());
  }

  /// The command the transcript's commands act on, or null.
  @Nullable String targetCommand() {
    return commandText(target());
  }

  @Nullable String copyMessageReason() {
    return targetMessage() == null ? "Choose a message in the transcript first." : null;
  }

  @Nullable String copyCommandReason() {
    if (targetCommand() != null) return null;
    return target() instanceof CallRow
        ? "This call ran no command."
        : "Choose a command in the transcript first.";
  }

  /// One message of the conversation, which a keyboard can reach and which shows a ring while it
  /// has focus.
  private static final class MessageRow extends StudioPanel {
    final JTextArea words;

    MessageRow(String role, JComponent content, JTextArea words) {
      super(new BorderLayout());
      this.words = words;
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

  /// One thing the agent said, a step with an accent dot that the keyboard can reach and that shows
  /// a ring while it has focus.
  private static final class Reply extends AgentStep {
    final MarkdownPane words;

    Reply(String role, MarkdownPane words) {
      this.words = words;
      focusable("Message from " + role);
    }
  }

  private static Component[] nonNull(@Nullable Component... parts) {
    return Arrays.stream(parts).filter(Objects::nonNull).toArray(Component[]::new);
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

  /// Gives a button or menu item an agent's words, which are never read as markup, whatever they
  /// start with. The property is set before the text, since text set earlier has had its markup
  /// view made already and a button does not remake it when the property changes.
  static <T extends AbstractButton> T agentButton(T button, String shown) {
    button.putClientProperty("html.disable", Boolean.TRUE);
    button.setText(shown);
    return button;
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
  @Nullable CallRow call(ToolCall tool) {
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
      var helper = helperOf(tool);
      if (AgentToolText.kind(tool.fields()) == AgentToolText.Kind.WRITE) {
        // An edit is a step of its own, and the next call starts a new run under it.
        activity = null;
      } else {
        if (activity == null || activity.getParent() != rows) {
          activity = new AgentActivity(site);
          addRow(activity);
        }
        row.group = activity;
        activity.add(row);
      }
      if (helper == null) addRow(row);
      else {
        row.under = helper.id;
        addRow(row, afterHelped(helper));
      }
    }
    row.update(tool);
    lastCall = row;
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
  void summarize(String notice, @Nullable String blocked, String simulated, Runnable review) {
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
  @Nullable AgentTurnSummary summary() {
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
  @Nullable CallRow row(String id) {
    return calls.get(id);
  }

  /// The helper agent's row a call was made under, when the call names one that is shown. A call
  /// that names another or one no longer shown is the agent's own, as far as the transcript can
  /// tell, and is not set in.
  private @Nullable CallRow helperOf(ToolCall tool) {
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
    // The turn's last step stays last: what the agent does next goes above it.
    int place = at;
    if (place < 0 && row != state && state.getParent() == rows)
      place = Arrays.asList(rows.getComponents()).indexOf(state);
    rows.add(row, place);
    if (row instanceof MessageRow || row instanceof Reply) menu.arm(row, row);
    else if (row instanceof CallRow call) menu.arm(call, call.toggle);
    hint.setVisible(false);
    fold();
    rows.revalidate();
    rows.repaint();
  }

  /// Shows what the running turn is doing as the last step, or takes the step away when none is.
  ///
  /// The step says what the turn waits for and, where the agent named one, the command: while the
  /// builder is asked, the command is the one the request in the dock is about. `says` is what a
  /// screen reader is told, in the words it has always been told in.
  ///
  /// @param phase what the turn is doing, or null when it is not running
  /// @param says the words for assistive technology
  void turnState(AgentTurnState.@Nullable Phase phase, String says) {
    this.phase = phase;
    this.says = says;
    refreshState();
  }

  /// The step as the turn and its calls stand now. Only a change is applied.
  private void refreshState() {
    if (phase == null) {
      if (state.getParent() == rows) {
        rows.remove(state);
        rows.revalidate();
        rows.repaint();
      }
      return;
    }
    state.show(phase, says, commandOfState());
    if (state.getParent() != rows) addRow(state);
  }

  /// The command the step shows: the call that waits for the builder, or the one the agent is
  /// running now.
  private String commandOfState() {
    if (phase == AgentTurnState.Phase.WAITING)
      for (var call : calls.values()) if (call.waits()) return call.acts();
    return phase == AgentTurnState.Phase.RUNNING && lastCall != null && lastCall.running()
        ? lastCall.acts()
        : "";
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
        if (call.asking) {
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

  /// One tool call of the agent, a step of the rail. A call that ran quietly is a plain row of its
  /// run, with a blank icon cell. A call that waits for the builder or was turned down has an icon
  /// that says so, and an edit has its own icon and the lines it added and removed, so none of them
  /// hides in a collapsed run.
  final class CallRow extends AgentStep {
    final String id;
    // What the row shows of the call. While a request for the call waits for an answer this
    // stays as it was asked, and what the agent sends after is kept in `held`.
    AgentFields fields = AgentFields.none();
    private @Nullable AgentFields held;
    // Whether the call is a sandboxed command's request to reach a host, which once named stays.
    private boolean network;
    // Studio's word for the call.
    final JLabel title = Ui.small("", "text-primary");
    // What the agent says the call acts on, drawn as the agent's: in code mode, never as markup.
    final JLabel subject = agentLine("");
    final JLabel state = Ui.small("", "text-secondary");
    // The lines an edit added and removed, once they are compared.
    final JLabel added = Ui.small("", "success-text");
    final JLabel removed = Ui.small("", "danger-text");
    // The chevron at the right end opens the details of the call.
    final JToggleButton toggle =
        Buttons.quietToggle(Icons.get("chevron-right"), "Tool details", Buttons.Height.COMPACT);
    // Why Studio let the call run without asking, shown under the row.
    final Prose allowance = Prose.small("", "text-secondary");
    private boolean allowedByStudio;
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
    @Nullable String under;
    // Whether the row is drawn set in.
    private boolean helped;
    // The fields the writes under the row are shown from, or null when none are shown.
    private @Nullable AgentFields changesOf;
    final JTextArea raw = area("", "code-small");
    private final Disclosure rawDetails =
        new Disclosure("Details", "agentToolRawDetails", rawContent());
    // Whether the request for this call waits in the dock. The row stays here, marked, and the
    // request is answered there.
    private boolean asking;
    // What Studio did with a request it would not show, said under the row for as long as it is.
    final Prose refusal = Prose.small("", "danger-text");
    @Nullable String outcome;
    // Whether the builder or Studio turned the request down, which the icon says.
    private boolean turnedDown;
    // The icon the cell shows now, so it is replaced only when the state it stands for changes.
    private String shownIcon = "";
    // The fields the counts of lines were asked for, so a late answer does not settle another call.
    private @Nullable AgentFields countedOf;
    // The run of calls the row is summarized in.
    @Nullable AgentActivity group;

    CallRow(String id) {
      this.id = id;
      setName("agentCall:" + id);
      var header = new StudioPanel(new BorderLayout(gap, 0));
      header.setOpaque(false);
      header.add(title, BorderLayout.WEST);
      header.add(subject, BorderLayout.CENTER);
      header.add(Ui.row(gap, added, removed, state), BorderLayout.EAST);
      subject.setName("agentCallSubject");
      added.setFont(StudioTheme.font("numeric"));
      removed.setFont(StudioTheme.font("numeric"));
      // The chevron is the control. The words beside it do what pressing it does.
      toggle.setName("agentCallToggle");
      toggle.setFocusable(true);
      toggle.setSelectedIcon(Icons.get("chevron-down"));
      toggle.addActionListener(e -> refreshDetails());
      toggle.setToolTipText("Show or hide tool details");
      header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
      header.addMouseListener(
          new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
              // A right click opens the row's menu and leaves the details as they are.
              if (SwingUtilities.isLeftMouseButton(event)) toggle.doClick();
            }
          });
      command.setVisible(false);
      detail.setVisible(false);
      changes.setVisible(false);
      rawDetails.setVisible(false);
      allowance.setName("agentCallAllowance");
      allowance.setVisible(false);
      refusal.setName("agentCallRefused");
      refusal.setVisible(false);
      shedNote.setName("agentCallShed");
      shedNote.setVisible(false);
      helperNote.setName("agentHelperNote");
      helperNote.setVisible(false);
      added.setVisible(false);
      removed.setVisible(false);
      rawDetails.toggle().addActionListener(e -> refreshDetails());
      content(
          Ui.stack(
              StudioTheme.px("space-2"),
              header,
              allowance,
              refusal,
              helperNote,
              shedNote,
              command,
              changes,
              detail,
              rawDetails),
          header);
      trailing(toggle);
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

    /// The command of a shell call as the row shows it, in code mode so a character that draws as
    /// nothing is written as its code and cannot ride along in a paste. Null for any other call and
    /// for a call whose long texts were given up.
    @Nullable String commandText() {
      if (!AgentToolText.command(fields)) return null;
      return AgentToolText.subject(fields, site.get()).map(AgentSaid::code).orElse(null);
    }

    /// How many characters of the agent's this call holds, shown and held.
    long characters() {
      return fields.characters() + (held != null && held != fields ? held.characters() : 0);
    }

    /// Whether the call waits for the builder's answer, and so keeps all of its text.
    boolean waits() {
      return held != null || asking;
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

    /// Marks the row as the call a request in the dock is about, or clears the mark.
    void asking(boolean on) {
      if (asking == on) return;
      asking = on;
      toggle.getAccessibleContext().setAccessibleDescription(on ? "Waiting for your answer" : null);
      refreshDetails();
      status();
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
      if (status.equals("completed") || status.equals("failed")) {
        outcome = null;
        turnedDown = false;
      }
      if (held != null) {
        held = next;
        return;
      }
      fields = next;
      render();
    }

    /// Records what the builder or Studio decided about the request for this call.
    ///
    /// @param label Studio's word for it
    /// @param down whether the request was turned down
    void decided(String label, boolean down) {
      outcome = label;
      turnedDown = down;
    }

    boolean turnedDown() {
      return turnedDown;
    }

    /// Records that Studio let the call run without asking, and why, to be shown under the row.
    ///
    /// @param label Studio's word for who allowed it
    /// @param reason Studio's reason, or an empty text
    void allowed(String label, String reason) {
      allowedByStudio = true;
      allowance.setText(reason.isEmpty() ? label : label + ": " + reason);
      allowance.setVisible(true);
      revalidate();
    }

    boolean allowedByStudio() {
      return allowedByStudio;
    }

    /// Whether the call is an edit, which is a step of its own and never folded into a run.
    boolean edits() {
      return AgentToolText.kind(latest()) == AgentToolText.Kind.WRITE;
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
                    Ui.pad(0, StudioTheme.px("space-16"), 0, 0),
                    BorderFactory.createCompoundBorder(
                        new GutterLine(), Ui.pad(0, StudioTheme.px("space-8"), 0, 0)))
                : null);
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

    /// Shows how many lines a finished edit added and removed, once they are compared. An edit that
    /// is still being made is not compared: its lines change with every update.
    private void showCounts() {
      var shown = latest();
      boolean done = edits() && "completed".equals(AgentToolText.status(shown));
      int more = 0;
      int fewer = 0;
      boolean known = done;
      if (done) {
        countedOf = shown;
        for (var change : AgentToolText.changes(shown)) {
          var counted = diffs.counts(change, () -> countsArrived(shown));
          if (counted.isEmpty()) {
            known = false;
            break;
          }
          more += counted.get().added();
          fewer += counted.get().removed();
        }
      }
      added.setText("+" + more);
      removed.setText("-" + fewer);
      added.setVisible(known && more > 0);
      removed.setVisible(known && fewer > 0);
    }

    private void countsArrived(AgentFields asked) {
      if (countedOf != asked || latest() != asked) return;
      showCounts();
      revalidate();
      changed.run();
    }

    void refreshDetails() {
      boolean pending = asking;
      // The row says what ran: Studio's word for the call, and beside it, as the agent's, the
      // command of a shell call or the file of a read or a write. A long one is cut here and
      // whole in the text under the row.
      var row = AgentToolText.row(fields, site.get(), network);
      title.setText(
          edits() && "completed".equals(AgentToolText.status(fields))
              ? row.studio().replaceFirst("^Edit", "Edited")
              : row.studio());
      toggle.getAccessibleContext().setAccessibleName(row.spoken());
      subject.setText(row.agents());
      subject.setVisible(!row.agents().isEmpty());
      boolean expanded = toggle.isSelected();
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
      showCounts();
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

    /// Whether the row shows with its run folded: what needs the builder, and every edit.
    boolean alwaysShown() {
      return needsAttention() || edits();
    }

    /// The command or file the call acts on, as the row says it, or an empty text.
    String acts() {
      return AgentToolText.row(latest(), site.get(), network).agents();
    }

    /// Whether the call has not finished, so the turn is running it.
    boolean running() {
      var status = AgentToolText.status(latest());
      return !status.equals("completed") && !status.equals("failed");
    }

    void status() {
      if (group != null) group.refresh();
      // The turn's last step says that the builder is asked. The row only carries the mark, so the
      // words are not said twice.
      var words =
          asking
              ? ""
              : outcome != null
                  ? outcome
                  : switch (AgentToolText.status(fields)) {
                    case "completed" -> "Completed";
                    case "in_progress" -> "Working";
                    case "failed" -> "Failed";
                    default -> "Waiting";
                  };
      state.setText(words);
      // A finished call needs no word: the check of its run says it. The others say where they are.
      state.setVisible(!words.isEmpty() && !words.equals("Completed"));
      boolean bad = !asking && (turnedDown || "failed".equals(AgentToolText.status(fields)));
      StudioTheme.fg(state, asking ? "warning-text" : bad ? "danger-text" : "text-secondary");
      showMark(asking, bad);
      refreshState();
    }

    private void showMark(boolean asking, boolean bad) {
      var icon = asking ? "warning" : bad && !edits() ? "error" : edits() ? "pencil" : "";
      if (icon.equals(shownIcon)) return;
      shownIcon = icon;
      if (icon.isEmpty()) marker(null);
      else
        icon(
            icon,
            asking ? "warning-text" : icon.equals("error") ? "danger-text" : "text-secondary");
    }
  }
}
