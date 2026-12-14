# Render PNG fixtures

The original bytes are from Assembly Engine revision `a62c79b1d2c5e3c8c0aabbd34cc3180d5832badc`. The invalid files are mutations of the valid image. Preserve the original bytes.

| File | Source or mutation | Contract outcome |
|---|---|---|
| `valid-two-idat.png` | `directories/one-box/renders/top.after.png`, unchanged bytes | Valid PNG with difference hash `55aa55aa33cc33cc`. |
| `invalid-extra-chunk.png` | Same source; inserts a CRC-correct `tEXt` chunk before `IDAT` | Invalid because the only permitted chunks are `IHDR`, `IDAT` and `IEND`. |
| `invalid-ihdr-dimensions.png` | Same source; changes IHDR width from 1600 to 1599 and recalculates its CRC | Invalid under R-RNDR-31. |
| `invalid-idat-chunk-size.png` | Same source; splits the concatenated IDAT stream into two equal, CRC-correct chunks | Invalid because the first IDAT chunk is not 65,536 bytes. |
| `invalid-zlib-header.png` | Same source; changes the second zlib header byte from `da` to `01`, then recalculates the IDAT CRC | Invalid because the stream does not start with `78 da`. |
| `invalid-row-filter.png` | Same source; changes the first decompressed row filter from 0 to 1 and recompresses the stream | Invalid because each row must use filter type 0. |

The comparison pairs exercise difference hashes at distances of three, four and five bits, and a pair with identical hashes and different bytes.
