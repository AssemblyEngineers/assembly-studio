package org.assemblyengine.studio.forms;

import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;

/// What choosing an unset setting will do. The picker row, its accessible description and the
/// form's behavior all read the same value, so the words cannot promise an effect the click does
/// not have.
sealed interface SettingChoice {
  Member member();

  /// A short outcome, shown beside the setting name before it is chosen.
  String label();

  /// A sentence that says what is written, and when.
  String description();

  /// Whether the edit reaches the element when the choice is made, as opposed to opening something
  /// the person completes.
  default boolean writesNow() {
    return switch (this) {
      case AdoptInPlace a -> true;
      case OverrideInherited o -> true;
      case WriteStarting w -> true;
      case RevealExisting r -> false;
      case StartDrawing d -> false;
      case OpenDraft o -> false;
      case StartList l -> false;
    };
  }

  /// Adopts the blocks already in the world, leaving them where they are.
  record AdoptInPlace(Member member) implements SettingChoice {
    @Override
    public String label() {
      return "Adopt matching blocks";
    }

    @Override
    public String description() {
      return "Keeps matching blocks where they are and lets this element take ownership of them.";
    }
  }

  /// Copies an inherited value into the element, so it stops following its source.
  record OverrideInherited(Member member, String source, MemberValue value)
      implements SettingChoice {
    @Override
    public String label() {
      return "Override inherited value";
    }

    @Override
    public String description() {
      return "Copies the inherited value into this element now. Later changes to its source ("
          + source
          + ") no longer apply here.";
    }
  }

  /// The field is already on the form because of a default. Nothing is written.
  record RevealExisting(Member member) implements SettingChoice {
    @Override
    public String label() {
      return "Show field";
    }

    @Override
    public String description() {
      return "Shows the field with its default. Nothing is written.";
    }
  }

  /// Hands the setting to the drawing tool. The value exists only once a shape is finished.
  record StartDrawing(Member member) implements SettingChoice {
    @Override
    public String label() {
      return "Draw it";
    }

    @Override
    public String description() {
      return "Starts drawing on the view. Nothing is written until you finish a shape.";
    }
  }

  /// Opens a field with no value. Nothing is written until the person enters one.
  record OpenDraft(Member member) implements SettingChoice {
    @Override
    public String label() {
      return "Enter a value";
    }

    @Override
    public String description() {
      return "Opens an empty field. Nothing is written until you enter a value.";
    }
  }

  /// Opens a list with nothing in it. An empty list says nothing, so writing one would only leave
  /// an empty setting behind if the person stops here.
  record StartList(Member member, MemberValue empty) implements SettingChoice {
    @Override
    public String label() {
      return "Start a list";
    }

    @Override
    public String description() {
      return "Opens an empty list. Nothing is written until you add to it.";
    }
  }

  /// Opens a field and writes its starting value at once.
  record WriteStarting(Member member, MemberValue initial) implements SettingChoice {
    @Override
    public String label() {
      return "Add with starting value";
    }

    @Override
    public String description() {
      return "Writes a starting value to this element now. You can change it afterward.";
    }
  }
}
