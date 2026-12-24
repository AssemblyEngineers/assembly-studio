package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.NativeResources.deleteProgram;
import static org.assemblyengine.studio.view3d.NativeResources.deleteVertexArray;
import static org.assemblyengine.studio.view3d.NativeResources.newVertexArray;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11C.GL_TRIANGLES;
import static org.lwjgl.opengl.GL30C.glBindVertexArray;
import static org.lwjgl.opengl.GL30C.glDepthMask;
import static org.lwjgl.opengl.GL30C.glDisable;
import static org.lwjgl.opengl.GL30C.glDrawArrays;
import static org.lwjgl.opengl.GL30C.glEnable;
import static org.lwjgl.opengl.GL30C.glGetUniformLocation;
import static org.lwjgl.opengl.GL30C.glUniform1f;
import static org.lwjgl.opengl.GL30C.glUniform3f;
import static org.lwjgl.opengl.GL30C.glUseProgram;

/// The canvas behind the scene: the canvas color at the edges, lifting toward `cad-canvas-glow` a
/// little below the middle of the view, so a model sits in a soft pool of light.
///
/// It is painted over the cleared frame and writes no depth, so the scene and the ground grid drawn
/// behind the scene test against the cleared depth exactly as they would without it. The corners
/// are the canvas color exactly, so whatever fades toward the canvas (far cells, the grid) still
/// meets the color around the view's edge.
///
/// The lift is a few levels in each channel. Spread over hundreds of pixels it would show as rings,
/// so the fragment shader dithers it: each pixel moves by less than half a level, the same amount
/// in every channel, which keeps the dithered tones on one line between the two colors and their
/// count close to the levels the lift spans.
///
/// Every method runs on the render thread, with the context current.
final class Backdrop {
  /// Where the pool of light is centered, in clip units below the middle of the view.
  static final float BELOW_MIDDLE = 0.15f;

  private static final String VERTEX_SHADER =
      """
      #version 410 core
      out vec2 vClip;
      void main() {
        // One triangle that covers the view, its corners from the vertex index.
        vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
        vClip = corner * 2.0 - 1.0;
        gl_Position = vec4(vClip, 0.0, 1.0);
      }
      """;

  private static final String FRAGMENT_SHADER =
      """
      #version 410 core
      in vec2 vClip;
      uniform vec3 uCanvas;
      uniform vec3 uGlow;
      // The view's width over its height, so the pool is round on screen and not stretched.
      uniform float uAspect;
      uniform float uBelow;
      out vec4 color;

      void main() {
        vec2 center = vec2(0.0, -uBelow);
        vec2 at = (vClip - center) * vec2(uAspect, 1.0);
        // The farthest corner is where the lift ends, so every corner is the canvas color.
        float reach = length(vec2(uAspect, 1.0 + uBelow));
        float lift = 1.0 - smoothstep(0.0, reach, length(at));
        vec3 rgb = mix(uCanvas, uGlow, lift * lift);
        // Interleaved gradient noise: a fixed pattern from the pixel's position, so a still view
        // does not shimmer. Kept under half a level, it never moves the canvas color itself.
        float noise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
        color = vec4(rgb + (noise - 0.5) * (0.98 / 255.0), 1.0);
      }
      """;

  private final int program;
  private final int emptyArray;
  private final int canvas;
  private final int glow;
  private final int aspect;
  private final int below;

  Backdrop() {
    program = GlScene.link(VERTEX_SHADER, FRAGMENT_SHADER);
    // A core profile draws nothing without a vertex array bound, though this one has no buffers.
    emptyArray = newVertexArray();
    canvas = glGetUniformLocation(program, "uCanvas");
    glow = glGetUniformLocation(program, "uGlow");
    aspect = glGetUniformLocation(program, "uAspect");
    below = glGetUniformLocation(program, "uBelow");
  }

  /// Paints the backdrop over the whole bound framebuffer. Leaves the depth test on and the depth
  /// mask on, as the draws after it expect.
  ///
  /// @param canvasRgb the canvas color at the edges, each channel from 0 to 1
  /// @param glowRgb the lifted color at the pool's center, each channel from 0 to 1
  /// @param widthOverHeight the view's aspect ratio
  void draw(float[] canvasRgb, float[] glowRgb, float widthOverHeight) {
    glUseProgram(program);
    glUniform3f(canvas, canvasRgb[0], canvasRgb[1], canvasRgb[2]);
    glUniform3f(glow, glowRgb[0], glowRgb[1], glowRgb[2]);
    glUniform1f(aspect, widthOverHeight);
    glUniform1f(below, BELOW_MIDDLE);
    glDisable(GL_DEPTH_TEST);
    glDepthMask(false);
    glBindVertexArray(emptyArray);
    glDrawArrays(GL_TRIANGLES, 0, 3);
    glBindVertexArray(0);
    glDepthMask(true);
    glEnable(GL_DEPTH_TEST);
  }

  /// Deletes the program and the vertex array.
  void release() {
    deleteVertexArray(emptyArray);
    deleteProgram(program);
  }
}
