package org.assemblyengine.studio.artifacts;

import static org.assemblyengine.studio.artifacts.RenderPng.Invalid.malformed;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;
import org.assemblyengine.studio.artifacts.RenderPng.Invalid;

/// Recognizes the Engine's PNG chunk sequence and copies its validated compressed data.
final class RenderPngChunks {
  private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
  private static final int IHDR = 0x49484452;
  private static final int IDAT = 0x49444154;
  private static final int IEND = 0x49454e44;
  private static final int MAX_DATA_CHUNK = 65_536;
  private static final int CHUNK_OVERHEAD = 12;
  private static final int HEADER_LENGTH = 13;

  static void checkSignature(byte[] bytes) throws Invalid {
    if (bytes.length < SIGNATURE.length + CHUNK_OVERHEAD + HEADER_LENGTH
        || !Arrays.equals(SIGNATURE, 0, SIGNATURE.length, bytes, 0, SIGNATURE.length))
      throw malformed("Invalid PNG signature");
  }

  /// The caller checks the signature and any byte hash before inspecting chunks.
  static byte[] readImageData(byte[] bytes) throws Invalid {
    var input = ByteBuffer.wrap(bytes).position(SIGNATURE.length);
    Chunk header = nextChunk(input);
    if (header.type() != IHDR) throw malformed("Invalid PNG chunk order or type");
    checkHeader(input, header);

    var data = new ByteArrayOutputStream();
    Chunk chunk = nextChunk(input);
    int previousLength = MAX_DATA_CHUNK;
    while (chunk.type() == IDAT) {
      // All IDAT chunks except the last must fill the Engine's chunk size.
      if (chunk.length() < 1 || chunk.length() > MAX_DATA_CHUNK || previousLength != MAX_DATA_CHUNK)
        throw malformed("Invalid PNG data chunk length");
      data.write(bytes, chunk.offset(), chunk.length());
      previousLength = chunk.length();
      chunk = nextChunk(input);
    }
    if (chunk.type() != IEND || chunk.length() != 0 || data.size() == 0)
      throw malformed("Invalid PNG chunk order or type");
    if (input.hasRemaining()) throw malformed("Trailing PNG data");
    return data.toByteArray();
  }

  private static Chunk nextChunk(ByteBuffer input) throws Invalid {
    if (!input.hasRemaining()) throw malformed("Incomplete PNG");
    if (input.remaining() < CHUNK_OVERHEAD) throw malformed("Truncated PNG chunk");
    int length = input.getInt();
    int type = input.getInt();
    int offset = input.position();
    if (length < 0 || length > input.remaining() - Integer.BYTES)
      throw malformed("Invalid PNG chunk length");
    var crc = new CRC32();
    crc.update(input.array(), offset - Integer.BYTES, length + Integer.BYTES);
    input.position(offset + length);
    if ((int) crc.getValue() != input.getInt()) throw malformed("Invalid PNG CRC");
    return new Chunk(type, offset, length);
  }

  private static void checkHeader(ByteBuffer input, Chunk header) throws Invalid {
    if (header.length() != HEADER_LENGTH) throw malformed("Invalid PNG header length");
    int offset = header.offset();
    if (input.getInt(offset) != RenderPng.WIDTH
        || input.getInt(offset + 4) != RenderPng.HEIGHT
        || input.get(offset + 8) != 8
        || input.get(offset + 9) != 2)
      throw new Invalid("Render image is not 1600 by 900 RGB8 PNG", true);
    if (input.get(offset + 10) != 0 || input.get(offset + 11) != 0 || input.get(offset + 12) != 0)
      throw malformed("Invalid PNG methods");
  }

  private record Chunk(int type, int offset, int length) {}

  private RenderPngChunks() {}
}
