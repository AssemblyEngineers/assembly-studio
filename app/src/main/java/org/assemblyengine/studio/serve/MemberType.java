package org.assemblyengine.studio.serve;

/// The type of an element or settings member. The type decides how the member's value crosses the
/// protocol, and so which [MemberValue] holds it.
public enum MemberType {
  INTEGER,
  /// Crosses as a string in the canonical spelling the design wrote, never as a JSON number.
  NUMBER,
  RESOURCE_ID,
  ELEMENT,
  DATA_FILE,
  CHOICE,
  SLOT,
  BOX,
  POSITIONS,
  ELEMENTS,
  RECORDS,
  /// A list of whole numbers, such as a radius for each inner corner of a line. It is a member's
  /// type only, never a record field's.
  INTEGERS,
  /// A record of block state property names to values, such as the `properties` of a `cells`
  /// element. It is a member's type only, never a record field's.
  PROPERTIES
}
