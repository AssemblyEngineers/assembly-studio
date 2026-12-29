package org.assemblyengine.studio.agent;

import org.jspecify.annotations.Nullable;

/// The parts of one reply, joined as they arrive and cut at [AgentLimits#REPLY] characters.
///
/// A reply is made safe to show as a whole and not part by part: a part can end in a backslash and
/// the next begin with `u`, or end in a letter and the next begin with its marks.
public final class AgentReply {
  private final StringBuilder text = new StringBuilder();
  private long more;
  private @Nullable String prose;

  public void add(AgentSaid part) {
    var raw = part.raw();
    int room = AgentLimits.REPLY - text.length();
    if (room >= raw.length()) text.append(raw);
    else {
      int end = Math.max(0, room);
      if (end > 0 && Character.isHighSurrogate(raw.charAt(end - 1))) end--;
      text.append(raw, 0, end);
      more += raw.length() - end;
    }
    prose = null;
  }

  /// Whether the reply was cut at the limit.
  public boolean isCut() {
    return more > 0;
  }

  /// How many characters past the limit were sent.
  public long more() {
    return more;
  }

  public boolean isEmpty() {
    return text.isEmpty();
  }

  /// The reply so far, in prose mode.
  public String prose() {
    if (prose == null)
      prose = AgentSaid.cut(text.toString(), AgentLimits.REPLY, Integer.MAX_VALUE).prose();
    return prose;
  }
}
