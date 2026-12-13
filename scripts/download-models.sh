#!/usr/bin/env bash
# Downloads the OCR model files for Qirtas into app/src/main/assets/.
# All files are free, Apache-2.0 licensed, and used fully offline.
#
# Supply-chain pinning (audit S0): every asset is verified against a
# pinned SHA-256 before it is accepted — for freshly downloaded files
# AND for files already present in a dirty checkout. A mismatch fails
# the build instead of silently shipping different model bytes. The
# URLs still track upstream branches, but a changed upstream file can
# no longer slip in unnoticed: update the hashes below in the same
# change that intentionally bumps a model.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OCR_DIR="$ROOT/app/src/main/assets/ocr"
TESS_DIR="$ROOT/app/src/main/assets/tessdata"
mkdir -p "$OCR_DIR" "$TESS_DIR"

HF="https://huggingface.co/OllmOne/PP-OCRv5/resolve/main"

sha256_of() { sha256sum "$1" | awk '{print $1}'; }

dl() { # url, dest, min_bytes, sha256
  local url="$1" dest="$2" min="$3" sha="$4" tmp size actual
  tmp="${dest}.part"

  if [ -s "$dest" ]; then
    actual="$(sha256_of "$dest")"
    if [ "$actual" = "$sha" ]; then
      echo "valid: $dest ($sha)"
      return
    fi
    echo "WARNING: existing $dest does not match pinned SHA-256 (got $actual) — re-downloading" >&2
    rm -f "$dest"
  fi

  rm -f "$tmp"
  echo "downloading $url"
  if ! curl --fail --location --retry 3 --retry-all-errors --connect-timeout 30 --max-time 600 -o "$tmp" "$url"; then
    rm -f "$tmp"
    echo "ERROR: download failed: $url" >&2
    exit 1
  fi

  size=$(stat -c%s "$tmp")
  if [ "$size" -lt "$min" ]; then
    rm -f "$tmp"
    echo "ERROR: $dest is only $size bytes (expected >= $min) — download may have failed" >&2
    exit 1
  fi
  actual="$(sha256_of "$tmp")"
  if [ "$actual" != "$sha" ]; then
    rm -f "$tmp"
    echo "ERROR: SHA-256 mismatch for $dest" >&2
    echo "  expected: $sha" >&2
    echo "  actual:   $actual" >&2
    exit 1
  fi
  mv "$tmp" "$dest"
  echo "ok: $dest ($size bytes, sha256 verified)"
}

# PaddleOCR PP-OCRv5 (HuggingFace LFS oids are the file SHA-256).
dl "$HF/pp-ocrv5_mobile_det.onnx"        "$OCR_DIR/pp-ocrv5_mobile_det.onnx"        4000000 1eb7b4f7ab657ebd1c66d5f79bca7497f29768a2e3c15e52daecbba1a8e4a039
dl "$HF/en_pp-ocrv5_mobile_rec.onnx"     "$OCR_DIR/en_pp-ocrv5_mobile_rec.onnx"     7000000 8307465d3c9ef2ba4055c3bd0be55aafe11f518630212b7598b70ccb376028ac
dl "$HF/arabic_pp-ocrv5_mobile_rec.onnx" "$OCR_DIR/arabic_pp-ocrv5_mobile_rec.onnx" 7000000 2768206d9a0ce48eba45b59619184e18161dde8f44115f029920ca17a9dc0384
dl "$HF/ppocrv5_en_dict.txt"             "$OCR_DIR/ppocrv5_en_dict.txt"             1000    e025a66d31f327ba0c232e03f407ae8d105e1e709e7ccb3f408aa778c24e70d6
dl "$HF/ppocrv5_arabic_dict.txt"         "$OCR_DIR/ppocrv5_arabic_dict.txt"         1000    7f92f7dbb9b75a4787a83bfb4f6d14a8ab515525130c9d40a9036f61cf6999e9

# Tesseract: eng/osd from tessdata_fast, ara (best quality) from tessdata_best.
dl "https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata" \
   "$TESS_DIR/eng.traineddata" 3000000 7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2
dl "https://github.com/tesseract-ocr/tessdata_best/raw/main/ara.traineddata" \
   "$TESS_DIR/ara.traineddata" 10000000 ab9d157d8e38ca00e7e39c7d5363a5239e053f5b0dbdb3167dde9d8124335896
dl "https://github.com/tesseract-ocr/tessdata_fast/raw/main/osd.traineddata" \
   "$TESS_DIR/osd.traineddata" 9000000 9cf5d576fcc47564f11265841e5ca839001e7e6f38ff7f7aacf46d15a96b00ff

echo "All OCR model files are in place and SHA-256 verified."
du -sh "$OCR_DIR" "$TESS_DIR"
