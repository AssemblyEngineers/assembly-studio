# Render PNG fixtures

The valid fixture is a 1600 by 900 RGB8 render whose image data spans two IDAT chunks.
The invalid fixtures each alter one part of that file. Preserve the fixture bytes so the
checks exercise the exact PNG encoding.

| File | Source or mutation | Contract outcome |
|---|---|---|
| `valid-two-idat.png` | Original fixture | Valid PNG with difference hash `55aa55aa33cc33cc`. |
| `invalid-extra-chunk.png` | Inserts a CRC-correct `tEXt` chunk before `IDAT` | Only `IHDR`, `IDAT` and `IEND` chunks are permitted. |
| `invalid-ihdr-dimensions.png` | Changes the `IHDR` width from 1600 to 1599 and recalculates its CRC | The header must specify exactly 1600 by 900 pixels. |
| `invalid-idat-chunk-size.png` | Splits the concatenated IDAT stream into two equal, CRC-correct chunks | Every IDAT chunk before the last must be 65,536 bytes. |
| `invalid-zlib-header.png` | Changes the second zlib header byte from `da` to `01` and recalculates the IDAT CRC | The stream must start with `78 da`. |
| `invalid-row-filter.png` | Changes the first decompressed row filter from 0 to 1 and recompresses the stream | Each row must use filter type 0. |

The comparison pairs exercise difference hashes at distances of three, four and five bits, and a pair with identical hashes and different bytes.
