package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.NativeResources.deleteProgram;
import static org.assemblyengine.studio.view3d.NativeResources.deleteVertexArray;
import static org.assemblyengine.studio.view3d.NativeResources.newVertexArray;
import static org.lwjgl.opengl.GL11C.GL_BLEND;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11C.GL_LEQUAL;
import static org.lwjgl.opengl.GL11C.GL_LESS;
import static org.lwjgl.opengl.GL11C.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_TRIANGLE_STRIP;
import static org.lwjgl.opengl.GL30C.glBindVertexArray;
import static org.lwjgl.opengl.GL30C.glBlendFunc;
import static org.lwjgl.opengl.GL30C.glDepthFunc;
import static org.lwjgl.opengl.GL30C.glDepthMask;
import static org.lwjgl.opengl.GL30C.glDisable;
import static org.lwjgl.opengl.GL30C.glDrawArrays;
import static org.lwjgl.opengl.GL30C.glEnable;
import static org.lwjgl.opengl.GL30C.glGetUniformLocation;
import static org.lwjgl.opengl.GL30C.glUniform1f;
import static org.lwjgl.opengl.GL30C.glUniform1i;
import static org.lwjgl.opengl.GL30C.glUniform2f;
import static org.lwjgl.opengl.GL30C.glUniform3f;
import static org.lwjgl.opengl.GL30C.glUniform3fv;
import static org.lwjgl.opengl.GL30C.glUniformMatrix4fv;
import static org.lwjgl.opengl.GL30C.glUseProgram;

import java.util.Collection;
import java.util.Optional;

/// The ground grid under the scene: a line every block and a stronger one every chunk, on the plane
/// of the scene's lowest cell, fading out with distance from the point the camera orbits.
///
/// It gives a model on an empty canvas a floor to stand on and the eye a cue for depth and scale.
/// It is drawn after the opaque scene, testing depth without writing it, so the scene hides it and
/// it hides nothing, and it ignores the cut region since it is not part of the world.
///
/// Captured terrain reaches down to the bottom of the world, where a plane under its lowest cell
/// would lie so far below the view that its fade ends before the canvas around the terrain. Under
/// such a scene the grid lies on its lowest surface instead and shows only on the empty canvas, so
/// it neither crosses the terrain or the water nor covers a cell lower than that surface.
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

  /// The deepest the world's tiles may reach under their lowest top and still have the grid lie
  /// under them. A sample's ground of a few blocks does; a capture down to the bottom of the world
  /// does not.
  static final int SHALLOW = CHUNK;

  /// The framebuffer pixels per screen pixel at which a line one framebuffer pixel wide is the
  /// hairline the grid is drawn for.
  private static final float HAIRLINE_SCALE = 2;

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
      // Whether the grid shows only where the scene drew nothing. It then lies on the far plane,
      // which only the cleared depth passes. Setting the depth here, and not per fragment, keeps
      // the depth of each sample, so the grid's edges along the scene stay as they were.
      uniform int uBehind;
      out vec2 vLocal;
      void main() {
        vec2 corner = vec2(gl_VertexID & 1, gl_VertexID >> 1) * 2.0 - 1.0;
        vLocal = uSquare.xy + corner * uSquare.z;
        vec3 world = vec3(uSnap.x + vLocal.x, uSnap.y, uSnap.z + vLocal.y);
        gl_Position = uViewProjection * vec4(world, 1.0);
        if (uBehind != 0) gl_Position.z = gl_Position.w;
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
      // How much of a line's ink is drawn, from 0 to 1.
      uniform float uWeight;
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
        float alpha = max(chunk, 0.7 * block) * fade * uWeight;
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
  private final int behind;
  private final int weight;

  /// Where the grid lies.
  ///
  /// @param y the height of the plane, in blocks
  /// @param behind whether the grid shows only where the scene drew nothing
  record Floor(int y, boolean behind) {}

  GroundGrid() {
    program = GlScene.link(VERTEX_SHADER, FRAGMENT_SHADER);
    // A core profile draws nothing without a vertex array bound, though this one has no buffers:
    // the corners come from the vertex index.
    emptyArray = newVertexArray();
    viewProjection = glGetUniformLocation(program, "uViewProjection");
    snap = glGetUniformLocation(program, "uSnap");
    square = glGetUniformLocation(program, "uSquare");
    fade = glGetUniformLocation(program, "uFade");
    ink = glGetUniformLocation(program, "uInk");
    behind = glGetUniformLocation(program, "uBehind");
    weight = glGetUniformLocation(program, "uWeight");
  }

  /// Where the grid lies under tiles with these bounds: under the lowest cell, unless the world's
  /// tiles reach deeper than [#SHALLOW] under the lowest of their tops, as captured terrain does.
  /// The grid then lies on that top, the lowest surface the scene has, behind the scene.
  ///
  /// @param world the bounds of the world's tiles
  /// @param design the bounds of the design's tiles
  /// @return the floor, or empty when there is no tile to stand on
  static Optional<Floor> floor(Collection<Bounds> world, Collection<Bounds> design) {
    int bottom = Integer.MAX_VALUE;
    int top = Integer.MAX_VALUE;
    for (Bounds tile : world) {
      bottom = Math.min(bottom, tile.minY());
      top = Math.min(top, tile.maxY());
    }
    for (Bounds tile : design) bottom = Math.min(bottom, tile.minY());
    if (bottom == Integer.MAX_VALUE) return Optional.empty();
    if (top == Integer.MAX_VALUE || top - bottom <= SHALLOW)
      return Optional.of(new Floor(bottom, false));
    return Optional.of(new Floor(top, true));
  }

  /// How much of a line's ink to draw on a display of this scale. A line is one framebuffer pixel
  /// wide, which is half a screen pixel where the scale is 2 and a whole one where it is 1. The
  /// wider line is drawn fainter by the same factor, so the grid stays as quiet on either display.
  ///
  /// @param pixelScale framebuffer pixels per screen pixel
  /// @return the share of the ink to draw, from 0 to 1
  static float weight(float pixelScale) {
    return Math.clamp(pixelScale / HAIRLINE_SCALE, 0f, 1f);
  }

  /// How far from the camera's target the grid shows, in blocks.
  static double reach(double distance) {
    return Math.clamp(distance * REACH_PER_DISTANCE, MIN_REACH, MAX_REACH);
  }

  /// Draws the grid on the plane `floor` names around the point under `target`, blending over what
  /// is drawn and hidden by it. Leaves the depth test on, the depth mask on and blending off, as
  /// the passes before it found them.
  ///
  /// @param matrix the camera's column-major view and projection
  /// @param target the point the camera orbits, in blocks
  /// @param distance how far the camera is from its target, in blocks
  /// @param floor where the plane lies, as [#floor(Collection, Collection)] finds it
  /// @param inkRgb the block line's color then the chunk line's, each channel from 0 to 1
  /// @param inkWeight the share of a line's ink to draw, as [#weight(float)] finds it
  void draw(
      float[] matrix,
      double[] target,
      double distance,
      Floor floor,
      float[] inkRgb,
      float inkWeight) {
    double reach = reach(distance);
    double snapX = Math.floor(target[0] / CHUNK) * CHUNK;
    double snapZ = Math.floor(target[2] / CHUNK) * CHUNK;
    glUseProgram(program);
    glUniformMatrix4fv(viewProjection, false, matrix);
    glUniform3f(snap, (float) snapX, floor.y() - BELOW_FLOOR, (float) snapZ);
    glUniform3f(square, (float) (target[0] - snapX), (float) (target[2] - snapZ), (float) reach);
    glUniform2f(fade, (float) (0.25 * reach), (float) reach);
    glUniform3fv(ink, inkRgb);
    glUniform1i(behind, floor.behind() ? 1 : 0);
    glUniform1f(weight, inkWeight);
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
    deleteVertexArray(emptyArray);
    deleteProgram(program);
  }
}
