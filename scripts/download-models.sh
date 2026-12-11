#!/usr/bin/env bash
# Downloads the OCR model files for Qirtas into app/src/main/assets/.
# All files are free, Apache-2.0 licensed, and used fully offline.
# URLs verified 2026-12-08 against the upstream listings:
#   - OllmOne/PP-OCRv5 (HuggingFace): pp-ocrv5_mobile_det.onnx 4.83 MB,
#     en_pp-ocrv5_mobile_rec.onnx 7.88 MB, arabic_pp-ocrv5_mobile_rec.onnx
#     8.03 MB, ppocrv5_en_dict.txt, ppocrv5_arabic_dict.txt
#   - tesseract-ocr/tessdata_fast (eng) and tessdata_best (ara)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OCR_DIR="$ROOT/app/src/main/assets/ocr"
TESS_DIR="$ROOT/app/src/main/assets/tessdata"
mkdir -p "$OCR_DIR" "$TESS_DIR"

HF="https://huggingface.co/OllmOne/PP-OCRv5/resolve/main"

dl() { # url, dest, min_bytes
  local url="$1" dest="$2" min="$3" tmp size
  tmp="${dest}.part"

  # Existing assets are validated too; a truncated file must never be
  # accepted just because it is non-empty.
  if [ -s "$dest" ]; then
    size=$(stat -c%s "$dest")
    if [ "$size" -ge "$min" ]; then
      echo "exists and valid: $dest ($size bytes)"
      return
    fi
    echo "removing undersized asset: $dest ($size < $min bytes)" >&2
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
  mv "$tmp" "$dest"
  echo "ok: $dest ($size bytes)"
}

dl "$HF/pp-ocrv5_mobile_det.onnx"        "$OCR_DIR/pp-ocrv5_mobile_det.onnx"        4000000
dl "$HF/en_pp-ocrv5_mobile_rec.onnx"     "$OCR_DIR/en_pp-ocrv5_mobile_rec.onnx"     7000000
dl "$HF/arabic_pp-ocrv5_mobile_rec.onnx" "$OCR_DIR/arabic_pp-ocrv5_mobile_rec.onnx" 7000000
dl "$HF/ppocrv5_en_dict.txt"             "$OCR_DIR/ppocrv5_en_dict.txt"             1000
dl "$HF/ppocrv5_arabic_dict.txt"         "$OCR_DIR/ppocrv5_arabic_dict.txt"         1000

dl "https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata" \
   "$TESS_DIR/eng.traineddata" 3000000
dl "https://github.com/tesseract-ocr/tessdata_best/raw/main/ara.traineddata" \
   "$TESS_DIR/ara.traineddata" 10000000
dl "https://github.com/tesseract-ocr/tessdata_fast/raw/main/osd.traineddata" \
   "$TESS_DIR/osd.traineddata" 9000000

echo "All OCR model files are in place."
du -sh "$OCR_DIR" "$TESS_DIR"
