package org.assemblyengine.studio.view3d;

import static org.lwjgl.opengl.GL11C.GL_BLEND;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11C.GL_LEQUAL;
import static org.lwjgl.opengl.GL11C.GL_LESS;
import static org.lwjgl.opengl.GL11C.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_TRIANGLE_STRIP;
import static org.lwjgl.opengl.GL30C.glBindVertexArray;
import static org.lwjgl.opengl.GL30C.glBlendFunc;
import static org.lwjgl.opengl.GL30C.glDeleteProgram;
import static org.lwjgl.opengl.GL30C.glDeleteVertexArrays;
import static org.lwjgl.opengl.GL30C.glDepthFunc;
import static org.lwjgl.opengl.GL30C.glDepthMask;
import static org.lwjgl.opengl.GL30C.glDisable;
import static org.lwjgl.opengl.GL30C.glDrawArrays;
import static org.lwjgl.opengl.GL30C.glEnable;
import static org.lwjgl.opengl.GL30C.glGenVertexArrays;
import static org.lwjgl.opengl.GL30C.glGetUniformLocation;
import static org.lwjgl.opengl.GL30C.glUniform2f;
import static org.lwjgl.opengl.GL30C.glUniform3f;
import static org.lwjgl.opengl.GL30C.glUniform3fv;
import static org.lwjgl.opengl.GL30C.glUniformMatrix4fv;
import static org.lwjgl.opengl.GL30C.glUseProgram;

/// The ground grid under the scene: a line every block and a stronger one every chunk, on the plane
/// of the scene's lowest cell, fading out with distance from the point the camera orbits.
///
/// It gives a model on an empty canvas a floor to stand on and the eye a cue for depth and scale.
/// It is drawn after the opaque scene, testing depth without writing it, so the scene hides it and
/// it hides nothing, and it ignores the cut region since it is not part of the world.
///
/// The square is centered on a point snapped to a chunk corner, and the lines are found from the
/// position within it. A world coordinate such as 600000 has a float step of 1/16 block, which
/// would make lines computed from it shimmer; the offset within the square stays small.
///
/// Every method runs on the render thread, with the context current.
final class GroundGrid {
  /// The blocks between the grid's stronger lines: a chunk.
  static final int CHUNK = 16;

  /// The nearest the fade reaches, in blocks, so a close view still shows some grid around it.
  private static final double MIN_REACH = 24;

  /// The farthest the fade reaches, in blocks. Past it the lines are finer than a pixel anyway.
  private static final double MAX_REACH = 512;

  /// How far the grid reaches, as a multiple of the camera's distance from its target.
  private static final double REACH_PER_DISTANCE = 1.6;

  // The grid lies just under the lowest cell, so the underside of that layer never fights it for
  // depth where the view looks up at it.
  private static final float BELOW_FLOOR = 1f / 64;

  private static final String VERTEX_SHADER =
      """
      #version 410 core
      uniform mat4 uViewProjection;
      // The chunk corner the square is laid around, in blocks, and the floor's height.
      uniform vec3 uSnap;
      // The square's center relative to uSnap, and its half width.
      uniform vec3 uSquare;
      out vec2 vLocal;
      void main() {
        vec2 corner = vec2(gl_VertexID & 1, gl_VertexID >> 1) * 2.0 - 1.0;
        vLocal = uSquare.xy + corner * uSquare.z;
        vec3 world = vec3(uSnap.x + vLocal.x, uSnap.y, uSnap.z + vLocal.y);
        gl_Position = uViewProjection * vec4(world, 1.0);
      }
      """;

  private static final String FRAGMENT_SHADER =
      """
      #version 410 core
      in vec2 vLocal;
      uniform vec3 uSquare;
      // Where the fade begins and where it ends, in blocks from the square's center.
      uniform vec2 uFade;
      // The colors of the block lines and of the chunk lines.
      uniform vec3 uInk[2];
      out vec4 color;

      // How much of this pixel a line of the given spacing covers, about a pixel wide whatever the
      // distance, from the screen derivatives of the position.
      float cover(vec2 at, float spacing) {
        vec2 cell = at / spacing;
        vec2 width = max(fwidth(cell), vec2(1e-5));
        vec2 off = abs(fract(cell - 0.5) - 0.5) / width;
        return 1.0 - min(min(off.x, off.y), 1.0);
      }

      void main() {
        float chunk = cover(vLocal, 16.0);
        float block = cover(vLocal, 1.0);
        // Block lines closer together than a few pixels turn to noise, so they give way to the
        // chunk lines as the view pulls back.
        vec2 step = fwidth(vLocal);
        block *= 1.0 - smoothstep(0.12, 0.35, max(step.x, step.y));
        float fade = 1.0 - smoothstep(uFade.x, uFade.y, distance(vLocal, uSquare.xy));
        float alpha = max(chunk, 0.7 * block) * fade;
        if (alpha < 0.004) discard;
        color = vec4(chunk >= block ? uInk[1] : uInk[0], alpha);
      }
      """;

  private final int program;
  private final int emptyArray;
  private final int viewProjection;
  private final int snap;
  private final int square;
  private final int fade;
  private final int ink;

  GroundGrid() {
    program = GlScene.link(VERTEX_SHADER, FRAGMENT_SHADER);
    // A core profile draws nothing without a vertex array bound, though this one has no buffers:
    // the corners come from the vertex index.
    emptyArray = glGenVertexArrays();
    viewProjection = glGetUniformLocation(program, "uViewProjection");
    snap = glGetUniformLocation(program, "uSnap");
    square = glGetUniformLocation(program, "uSquare");
    fade = glGetUniformLocation(program, "uFade");
    ink = glGetUniformLocation(program, "uInk");
  }

  /// How far from the camera's target the grid shows, in blocks.
  static double reach(double distance) {
    return Math.clamp(distance * REACH_PER_DISTANCE, MIN_REACH, MAX_REACH);
  }

  /// Draws the grid on the plane at `floor` around the point under `target`, blending over what is
  /// drawn and hidden by it. Leaves the depth test on, the depth mask on and blending off, as the
  /// passes before it found them.
  ///
  /// @param matrix the camera's column-major view and projection
  /// @param target the point the camera orbits, in blocks
  /// @param distance how far the camera is from its target, in blocks
  /// @param floor the height of the plane, the bottom of the scene's lowest cells
  /// @param inkRgb the block line's color then the chunk line's, each channel from 0 to 1
  void draw(float[] matrix, double[] target, double distance, int floor, float[] inkRgb) {
    double reach = reach(distance);
    double snapX = Math.floor(target[0] / CHUNK) * CHUNK;
    double snapZ = Math.floor(target[2] / CHUNK) * CHUNK;
    glUseProgram(program);
    glUniformMatrix4fv(viewProjection, false, matrix);
    glUniform3f(snap, (float) snapX, floor - BELOW_FLOOR, (float) snapZ);
    glUniform3f(square, (float) (target[0] - snapX), (float) (target[2] - snapZ), (float) reach);
    glUniform2f(fade, (float) (0.25 * reach), (float) reach);
    glUniform3fv(ink, inkRgb);
    glEnable(GL_DEPTH_TEST);
    glDepthFunc(GL_LEQUAL);
    glDepthMask(false);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glBindVertexArray(emptyArray);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
    glDisable(GL_BLEND);
    glDepthMask(true);
    glDepthFunc(GL_LESS);
  }

  /// Deletes the program and the vertex array.
  void release() {
    glDeleteVertexArrays(emptyArray);
    glDeleteProgram(program);
  }
}
