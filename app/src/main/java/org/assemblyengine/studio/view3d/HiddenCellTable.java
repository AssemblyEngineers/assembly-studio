package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.NativeResources.deleteBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.deleteTexture;
import static org.assemblyengine.studio.view3d.NativeResources.newBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.newTexture;
import static org.lwjgl.opengl.GL11C.glBindTexture;
import static org.lwjgl.opengl.GL11C.glGetInteger;
import static org.lwjgl.opengl.GL13C.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13C.glActiveTexture;
import static org.lwjgl.opengl.GL15C.GL_STATIC_DRAW;
import static org.lwjgl.opengl.GL15C.glBindBuffer;
import static org.lwjgl.opengl.GL15C.glBufferData;
import static org.lwjgl.opengl.GL20C.glGetUniformLocation;
import static org.lwjgl.opengl.GL20C.glUniform1f;
import static org.lwjgl.opengl.GL20C.glUniform1i;
import static org.lwjgl.opengl.GL20C.glUniform3i;
import static org.lwjgl.opengl.GL30C.GL_R32UI;
import static org.lwjgl.opengl.GL30C.GL_RGBA32I;
import static org.lwjgl.opengl.GL31C.GL_MAX_TEXTURE_BUFFER_SIZE;
import static org.lwjgl.opengl.GL31C.GL_TEXTURE_BUFFER;
import static org.lwjgl.opengl.GL31C.glTexBuffer;

/// The copy of a [HiddenCells] the scene's shader reads, as two buffers.
///
/// Every method needs the context current, and those that set a uniform need the program in use.
final class HiddenCellTable {
  // The atlas has unit 0. Samplers of different kinds may not share a unit, even unread.
  private static final int TABLE_UNIT = 1;
  private static final int BITS_UNIT = 2;

  private final int tableSampler;
  private final int bitsSampler;
  private final int slotsUniform;
  private final int lowUniform;
  private final int highUniform;
  private final int fromUniform;
  private final int tableBuffer = newBuffer();
  private final int bitsBuffer = newBuffer();
  private final int tableTexture = newTexture();
  private final int bitsTexture = newTexture();
  private final int mostTexels = glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE);
  private HiddenCells sent;

  HiddenCellTable(int program) {
    tableSampler = glGetUniformLocation(program, "uHiddenTable");
    bitsSampler = glGetUniformLocation(program, "uHiddenBits");
    slotsUniform = glGetUniformLocation(program, "uHiddenSlots");
    lowUniform = glGetUniformLocation(program, "uHiddenLow");
    highUniform = glGetUniformLocation(program, "uHiddenHigh");
    fromUniform = glGetUniformLocation(program, "uHideFrom");
    // A sampler with no storage behind it is undefined to draw with, so both start with one entry.
    fill(tableBuffer, tableTexture, GL_RGBA32I, new int[HiddenCells.ENTRY]);
    fill(bitsBuffer, bitsTexture, GL_R32UI, new int[1]);
    sent = HiddenCells.NONE;
  }

  /// Takes the cells to hide, and sends them when they are not the ones already here.
  void show(HiddenCells cells) {
    if (cells == sent) return;
    sent = cells;
    if (!drawable()) return;
    fill(tableBuffer, tableTexture, GL_RGBA32I, cells.table());
    fill(bitsBuffer, bitsTexture, GL_R32UI, cells.bits());
  }

  /// Whether there are cells to hide, and the driver has room to look them up. A driver may stop at
  /// 65,536 entries, and past that the world's own blocks stay under the ones drawn over them.
  private boolean drawable() {
    return !sent.isEmpty() && sent.slots() <= mostTexels && sent.bits().length <= mostTexels;
  }

  private static void fill(int buffer, int texture, int format, int[] values) {
    glBindBuffer(GL_TEXTURE_BUFFER, buffer);
    glBufferData(GL_TEXTURE_BUFFER, values, GL_STATIC_DRAW);
    glBindTexture(GL_TEXTURE_BUFFER, texture);
    glTexBuffer(GL_TEXTURE_BUFFER, format, buffer);
    glBindTexture(GL_TEXTURE_BUFFER, 0);
    glBindBuffer(GL_TEXTURE_BUFFER, 0);
  }

  /// Puts the table where the shader looks for it and hides nothing yet.
  void bind() {
    glActiveTexture(GL_TEXTURE0 + TABLE_UNIT);
    glBindTexture(GL_TEXTURE_BUFFER, tableTexture);
    glActiveTexture(GL_TEXTURE0 + BITS_UNIT);
    glBindTexture(GL_TEXTURE_BUFFER, bitsTexture);
    glActiveTexture(GL_TEXTURE0);
    glUniform1i(tableSampler, TABLE_UNIT);
    glUniform1i(bitsSampler, BITS_UNIT);
    if (drawable()) {
      glUniform3i(lowUniform, sent.low(0), sent.low(1), sent.low(2));
      glUniform3i(highUniform, sent.high(0), sent.high(1), sent.high(2));
    }
    off();
  }

  /// Hides the cells in the draws that follow, from the pixel column `x` on.
  void from(int x) {
    glUniform1f(fromUniform, x);
    glUniform1i(slotsUniform, drawable() ? sent.slots() : 0);
  }

  /// Hides nothing in the draws that follow.
  void off() {
    glUniform1i(slotsUniform, 0);
  }

  void release() {
    deleteTexture(tableTexture);
    deleteTexture(bitsTexture);
    deleteBuffer(tableBuffer);
    deleteBuffer(bitsBuffer);
  }
}
