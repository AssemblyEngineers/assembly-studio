package org.assemblyengine.studio.agent;

/// The most of anything an agent sends that Studio takes in.
///
/// An agent is not trusted and decides how much it sends. Each limit here is applied once, where a
/// message becomes Studio's values ([AgentProtocol], [AgentFields]) or where rows are added to the
/// conversation, so that everything after that point is cheap whatever the agent sent: laying out a
/// row, comparing two texts, drawing a request. What is over a limit is cut and the cut is said in
/// the text itself ([AgentSaid]) or by a count. Nothing is left out without a word.
public final class AgentLimits {
  private AgentLimits() {}

  /// Characters of a call id, an option id or a session id. A longer one is refused: an id is
  /// answered with, so it cannot be cut.
  public static final int ID = 200;

  /// Characters of a call's title, its name, and any other one-line label.
  public static final int TITLE = 300;

  /// Characters of a command.
  public static final int COMMAND = 20_000;

  /// Lines of a command.
  public static final int COMMAND_LINES = 400;

  /// Characters of the old or the new text of one diff.
  public static final int DIFF = 100_000;

  /// Lines of the old or the new text of one diff. Two texts within it are compared in bounded
  /// time, off the event thread. A text that was cut is not compared at all.
  public static final int DIFF_LINES = 2_000;

  /// Content blocks of one call.
  public static final int CONTENT_BLOCKS = 20;

  /// Locations of one call.
  public static final int LOCATIONS = 20;

  /// Choices of one permission request.
  public static final int OPTIONS = 8;

  /// Characters of the agent's own label for a choice.
  public static final int OPTION_LABEL = 80;

  /// Config options of one session, such as its model and its mode. The rest are not offered.
  public static final int CONFIG_OPTIONS = 16;

  /// Choices of one config option. A model list can run to hundreds. The rest are counted, not
  /// offered.
  public static final int CONFIG_CHOICES = 2_000;

  /// Characters of one part of a reply.
  public static final int CHUNK = 16_000;

  /// Characters of one reply that the conversation shows.
  public static final int REPLY = 200_000;

  /// Characters of any other text in a call, such as its output.
  public static final int TEXT = 20_000;

  /// Entries of any other list or object in a call.
  public static final int ENTRIES = 64;

  /// Characters of the name of a field.
  public static final int KEY = 80;

  /// How deep a call's fields nest.
  public static final int DEPTH = 8;

  /// Values in all of one call's fields.
  public static final int VALUES = 2_000;

  /// Characters in all of one call's fields, however many updates fill it in. Each text past it is
  /// cut to its first [#KEPT] characters, so with [#VALUES] a call holds at most [#CALL_MOST].
  public static final int CALL = 1_000_000;

  /// Characters of a text a call keeps when it gives up its long ones, or has no room for more.
  public static final int KEPT = 300;

  /// The most characters one call can hold: its limit, and a short start of every text past it with
  /// its name.
  public static final int CALL_MOST = CALL + VALUES * (KEPT + KEY);

  /// Characters in the fields of all the calls of the conversation. Past it, the calls that no
  /// longer wait for an answer give up their long texts, oldest first.
  public static final int CALLS = 8_000_000;

  /// Characters of one line of what an agent process writes to its error stream.
  public static final int STDERR_LINE = 4_000;

  /// Characters of all the lines kept of an agent process's error stream.
  public static final int STDERR = 64_000;

  /// Rows of one turn that speak in turn: past it, what the agent says next is added to the last
  /// row, so an agent that changes speaker with every character adds no rows.
  public static final int TURN_MESSAGES = 60;

  /// Tool calls of one turn that get a row. The rest are counted in one row.
  public static final int TURN_CALLS = 200;

  /// Rows of the conversation. Older ones fold into one row that counts them.
  public static final int ROWS = 400;

  /// Characters of the complete transcript. Older text is cut from its start.
  public static final int TRANSCRIPT = 400_000;

  /// Milliseconds two texts may take to compare before the comparison is given up.
  public static final int DIFF_MILLIS = 2_000;
}
