#!/usr/bin/env bash
# Runs the app's REAL native editing code on your PC against a real PDFium build, no phone needed.
# Usage (from the repo root):   bash tools/native-host-test/run_host_tests.sh
# Needs: g++, python3, and `pip install pypdfium2 reportlab`
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
SRC="$ROOT/app/src/main/cpp/pdfedit"
HDR="$ROOT/app/src/main/cpp/pdfium-headers"
LIB="$(python3 -c 'import pypdfium2_raw,os;print(os.path.dirname(pypdfium2_raw.__file__))')"
OUT="$HERE/build"; mkdir -p "$OUT"; cd "$OUT"

python3 "$HERE/mkpdfs.py"                       # writes A_single.pdf and B_perword.pdf (needs DejaVu fonts)
python3 "$HERE/tricky_layouts_mk.py"            # writes tricky.pdf and lines.json (needs DejaVu fonts)
g++ -std=c++17 -O1 -I"$HDR" -I"$SRC" "$HERE/edit_one_object_test.cpp" \
    "$SRC/EditingDocument.cpp" "$SRC/TextMutation.cpp" "$SRC/Save.cpp" \
    -L"$LIB" -l:libpdfium.so -Wl,-rpath,"$LIB" -o one_object_test
g++ -std=c++17 -O1 -I"$HDR" -I"$SRC" "$HERE/edit_multi_object_prototype.cpp" \
    "$SRC/EditingDocument.cpp" "$SRC/Save.cpp" \
    -L"$LIB" -l:libpdfium.so -Wl,-rpath,"$LIB" -o multi_object_prototype
g++ -std=c++17 -O1 -I"$HDR" -I"$SRC" "$HERE/line_edit_test.cpp" \
    "$SRC/EditingDocument.cpp" "$SRC/TextMutation.cpp" "$SRC/Save.cpp" \
    -L"$LIB" -l:libpdfium.so -Wl,-rpath,"$LIB" -o line_edit_test
g++ -std=c++17 -O1 -I"$HDR" -I"$SRC" "$HERE/replacement_edit_test.cpp" \
    "$SRC/EditingDocument.cpp" "$SRC/TextMutation.cpp" "$SRC/Save.cpp" \
    -L"$LIB" -l:libpdfium.so -Wl,-rpath,"$LIB" -o replacement_edit_test
g++ -std=c++17 -O1 -I"$HDR" -I"$SRC" "$HERE/tricky_layouts_test.cpp" \
    "$SRC/EditingDocument.cpp" "$SRC/TextMutation.cpp" "$SRC/Save.cpp" \
    -L"$LIB" -l:libpdfium.so -Wl,-rpath,"$LIB" -o tricky_layouts_test
g++ -std=c++17 -O1 -I"$HDR" -I"$SRC" "$HERE/inplace_style_test.cpp" \
    "$SRC/EditingDocument.cpp" "$SRC/TextMutation.cpp" "$SRC/Save.cpp" \
    -L"$LIB" -l:libpdfium.so -Wl,-rpath,"$LIB" -o inplace_style_test
g++ -std=c++17 -O1 -I"$HDR" -I"$SRC" "$HERE/faux_style_test.cpp" \
    "$SRC/EditingDocument.cpp" "$SRC/TextMutation.cpp" "$SRC/Save.cpp" \
    -L"$LIB" -l:libpdfium.so -Wl,-rpath,"$LIB" -o faux_style_test

# The two cases from the review: a one-object line and a one-object-per-word line.
./line_edit_test A_single.pdf A_edited.pdf "Arnold Sampson"
./line_edit_test B_perword.pdf B_edited.pdf "Arnold Sampson"

# The replacement path with a bundled font: same origin, same height, same size.
FONT="$ROOT/app/src/main/assets/fonts/liberation/LiberationSans-Regular.ttf"
# Same text: the ink box is comparable, so the height check is meaningful.
./replacement_edit_test A_single.pdf A_replaced.pdf "$FONT" "KOFORIDUA TECHNICAL UNIVERSITY"
./replacement_edit_test B_perword.pdf B_replaced.pdf "$FONT" "KOFORIDUA TECHNICAL UNIVERSITY"
# Different text: the new object still starts on the original left edge.
./replacement_edit_test A_single.pdf A_replaced_new.pdf "$FONT" "Arnold Sampson"

# A colour-only change is applied in place: the line keeps its embedded font,
# and undo puts the page's own colour back the same way.
./inplace_style_test A_single.pdf A_inplace.pdf
./inplace_style_test B_perword.pdf B_inplace.pdf

# Bold and italic are drawn onto the line's own text object: the PDF's embedded
# font stays, the glyphs thicken or lean, and undo restores the line exactly.
./faux_style_test A_single.pdf A_styled.pdf
./faux_style_test B_perword.pdf B_styled.pdf

# Tricky layouts: one text object per line, per word, NBSP, ligatures,
# superscript, faux bold, per character, letter-spaced, two columns, bold word
# in a sentence. Expected result for all ten: OK.
python3 -c "
import json, subprocess, sys
lines = json.load(open('$HERE/lines.json'))
names = ['normal','per_word','nbsp','ligature','superscript','faux_bold','per_char','letterspaced','two_columns','mixed_bold']
all_ok = True
for name in names:
    y = lines[name]
    r = subprocess.run(['./tricky_layouts_test', 'tricky.pdf', '50', str(y-15), '600', str(y+15), name.replace('_',' ').title()],
                       capture_output=True, text=True, cwd='$OUT')
    ok = r.returncode == 0
    if not ok:
        all_ok = False
        print(f'FAIL {name}: rc={r.returncode} stdout={r.stdout.strip()} stderr={r.stderr.strip()}')
    else:
        print(f'OK   {name}: {r.stdout.strip()}')
sys.exit(0 if all_ok else 1)
"
echo "ALL HOST TESTS PASSED"
