package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.NativeResources.allocInts;
import static org.assemblyengine.studio.view3d.NativeResources.deleteBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.deleteFramebuffer;
import static org.assemblyengine.studio.view3d.NativeResources.deleteProgram;
import static org.assemblyengine.studio.view3d.NativeResources.deleteTexture;
import static org.assemblyengine.studio.view3d.NativeResources.deleteVertexArray;
import static org.assemblyengine.studio.view3d.NativeResources.free;
import static org.assemblyengine.studio.view3d.NativeResources.newBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.newFramebuffer;
import static org.assemblyengine.studio.view3d.NativeResources.newTexture;
import static org.assemblyengine.studio.view3d.NativeResources.newVertexArray;
import static org.lwjgl.opengl.GL11C.GL_BACK;
import static org.lwjgl.opengl.GL11C.GL_CULL_FACE;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_COMPONENT;
import static org.lwjgl.opengl.GL11C.GL_FLOAT;
import static org.lwjgl.opengl.GL11C.GL_FRONT;
import static org.lwjgl.opengl.GL11C.GL_GREATER;
import static org.lwjgl.opengl.GL11C.GL_INT;
import static org.lwjgl.opengl.GL11C.GL_LESS;
import static org.lwjgl.opengl.GL11C.GL_NEAREST;
import static org.lwjgl.opengl.GL11C.GL_NONE;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11C.GL_TRIANGLES;
import static org.lwjgl.opengl.GL11C.GL_VIEWPORT;
import static org.lwjgl.opengl.GL11C.glBindTexture;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearDepth;
import static org.lwjgl.opengl.GL11C.glCullFace;
import static org.lwjgl.opengl.GL11C.glDepthFunc;
import static org.lwjgl.opengl.GL11C.glDisable;
import static org.lwjgl.opengl.GL11C.glDrawBuffer;
import static org.lwjgl.opengl.GL11C.glEnable;
import static org.lwjgl.opengl.GL11C.glGetInteger;
import static org.lwjgl.opengl.GL11C.glGetIntegerv;
import static org.lwjgl.opengl.GL11C.glReadBuffer;
import static org.lwjgl.opengl.GL11C.glTexImage2D;
import static org.lwjgl.opengl.GL11C.glTexParameteri;
import static org.lwjgl.opengl.GL15C.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15C.GL_STATIC_DRAW;
import static org.lwjgl.opengl.GL15C.glBindBuffer;
import static org.lwjgl.opengl.GL15C.glBufferData;
import static org.lwjgl.opengl.GL20C.glEnableVertexAttribArray;
import static org.lwjgl.opengl.GL20C.glGetUniformLocation;
import static org.lwjgl.opengl.GL20C.glUniform1f;
import static org.lwjgl.opengl.GL20C.glUniformMatrix4fv;
import static org.lwjgl.opengl.GL20C.glUseProgram;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_ATTACHMENT;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_COMPONENT32F;
import static org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_COMPLETE;
import static org.lwjgl.opengl.GL30C.GL_READ_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_READ_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.GL30C.glBindFramebuffer;
import static org.lwjgl.opengl.GL30C.glBindVertexArray;
import static org.lwjgl.opengl.GL30C.glCheckFramebufferStatus;
import static org.lwjgl.opengl.GL30C.glFramebufferTexture2D;
import static org.lwjgl.opengl.GL30C.glVertexAttribIPointer;
import static org.lwjgl.opengl.GL31C.glDrawArraysInstanced;
import static org.lwjgl.opengl.GL32C.GL_DEPTH_CLAMP;
import static org.lwjgl.opengl.GL33C.glVertexAttribDivisor;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.jspecify.annotations.Nullable;

/// The far side, at every pixel, of the cells of the element seen through to, grown by [#MARGIN].
/// The world passes dim a surface that is nearer than it, which is terrain standing between the eye
/// and the element from wherever the eye is, whatever the depth or length of the element.
///
/// Only the back faces of the grown boxes are drawn, keeping the farthest: the far side of a box is
/// one of them, and they are still there when the eye is inside the box. A pixel no box covers
/// stays at depth 0, which nothing is nearer than. The boxes are not cut: a cut region removes what
/// it removes and no more.
///
/// Every method runs on the render thread, with the context current.
final class SeeThroughDepth {
  /// How far the cells are grown, in blocks. It is off the sixteenths that block faces lie on, so
  /// no terrain face sits exactly on a far side and flickers.
  static final float MARGIN = 3 + 1f / 32;

  private static final int INTS_PER_BOX = 6;

  private static final String VERTEX_SHADER =
      """
      #version 410 core
      layout(location = 0) in ivec3 aLow;
      layout(location = 1) in ivec3 aHigh;
      uniform mat4 uViewProjection;
      uniform float uMargin;

      // The two triangles of each face by corner, where bit 0 is x, bit 1 is y and bit 2 is z,
      // wound counterclockwise seen from outside.
      const int CORNERS[36] = int[36](
          0, 4, 6, 0, 6, 2,  1, 3, 7, 1, 7, 5,  0, 1, 5, 0, 5, 4,
          2, 6, 7, 2, 7, 3,  0, 2, 3, 0, 3, 1,  4, 5, 7, 4, 7, 6);

      void main() {
        int corner = CORNERS[gl_VertexID];
        vec3 high = vec3(corner & 1, (corner >> 1) & 1, (corner >> 2) & 1);
        // The high cell is inclusive, so its far face is one block past it.
        vec3 at = mix(vec3(aLow) - uMargin, vec3(aHigh) + 1.0 + uMargin, high);
        gl_Position = uViewProjection * vec4(at, 1.0);
      }
      """;

  private static final String FRAGMENT_SHADER =
      """
      #version 410 core
      void main() {
      }
      """;

  private final int program;
  private final int viewProjection;
  private final int margin;
  private final int array;
  private final int instances;
  private final int framebuffer;
  private final int texture;
  private int width;
  private int height;
  private @Nullable List<Box> uploaded;

  SeeThroughDepth() {
    program = GlScene.link(VERTEX_SHADER, FRAGMENT_SHADER);
    viewProjection = glGetUniformLocation(program, "uViewProjection");
    margin = glGetUniformLocation(program, "uMargin");
    array = newVertexArray();
    instances = newBuffer();
    framebuffer = newFramebuffer();
    texture = newTexture();
    glBindVertexArray(array);
    glBindBuffer(GL_ARRAY_BUFFER, instances);
    int stride = INTS_PER_BOX * Integer.BYTES;
    for (int corner = 0; corner < 2; corner++) {
      glVertexAttribIPointer(corner, 3, GL_INT, stride, 3L * corner * Integer.BYTES);
      glVertexAttribDivisor(corner, 1);
      glEnableVertexAttribArray(corner);
    }
    glBindVertexArray(0);
  }

  /// Draws `boxes` into a depth texture the size of the viewport and returns it. The framebuffer
  /// bound before is bound again, and the depth and cull state are left as a frame begins with
  /// them. The program in use is not restored.
  int draw(float[] matrix, List<Box> boxes) {
    int drawBefore = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
    int readBefore = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
    var viewport = new int[4];
    glGetIntegerv(GL_VIEWPORT, viewport);
    bindTarget(viewport[2], viewport[3]);
    upload(boxes);

    glClearDepth(0);
    glClear(GL_DEPTH_BUFFER_BIT);
    glClearDepth(1);
    glDepthFunc(GL_GREATER);
    glEnable(GL_CULL_FACE);
    glCullFace(GL_FRONT);
    // A far side beyond the far plane is still beyond every surface in front of it.
    glEnable(GL_DEPTH_CLAMP);
    glUseProgram(program);
    glUniformMatrix4fv(viewProjection, false, matrix);
    glUniform1f(margin, MARGIN);
    glBindVertexArray(array);
    glDrawArraysInstanced(GL_TRIANGLES, 0, 36, boxes.size());
    glBindVertexArray(0);
    glDisable(GL_DEPTH_CLAMP);
    glCullFace(GL_BACK);
    glDisable(GL_CULL_FACE);
    glDepthFunc(GL_LESS);

    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawBefore);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, readBefore);
    return texture;
  }

  private void bindTarget(int wide, int high) {
    boolean resized = wide != width || high != height;
    if (resized) {
      glBindTexture(GL_TEXTURE_2D, texture);
      glTexImage2D(
          GL_TEXTURE_2D,
          0,
          GL_DEPTH_COMPONENT32F,
          wide,
          high,
          0,
          GL_DEPTH_COMPONENT,
          GL_FLOAT,
          (ByteBuffer) null);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
      glBindTexture(GL_TEXTURE_2D, 0);
      width = wide;
      height = high;
    }
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
    if (!resized) return;
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, texture, 0);
    glDrawBuffer(GL_NONE);
    glReadBuffer(GL_NONE);
    int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    if (status != GL_FRAMEBUFFER_COMPLETE)
      throw new IllegalStateException("See-through depth target is incomplete: " + status);
  }

  // The same list is given frame after frame while the element and its cells stay as they are.
  private void upload(List<Box> boxes) {
    if (boxes == uploaded) return;
    var data = allocInts(boxes.size() * INTS_PER_BOX);
    try {
      for (var box : boxes) {
        data.put(box.minX()).put(box.minY()).put(box.minZ());
        data.put(box.maxX()).put(box.maxY()).put(box.maxZ());
      }
      data.flip();
      glBindBuffer(GL_ARRAY_BUFFER, instances);
      glBufferData(GL_ARRAY_BUFFER, data, GL_STATIC_DRAW);
    } finally {
      free(data);
    }
    uploaded = boxes;
  }

  /// Deletes every GL object this made.
  void release() {
    deleteFramebuffer(framebuffer);
    deleteTexture(texture);
    deleteBuffer(instances);
    deleteVertexArray(array);
    deleteProgram(program);
  }
}
