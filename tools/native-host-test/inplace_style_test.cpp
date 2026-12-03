// Host test for a colour-only formatting change: TextMutation::editLine with
// forceReplace = false must recolour the line's existing text object in place,
// keeping its embedded font (identical glyph widths, so identical bounds), its
// size and its geometry. Undo is the same in-place call with the original
// colour, and must put the page's own colour back.
#include "EditingDocument.h"
#include "TextMutation.h"
#include "Save.h"
#include <fpdfview.h>
#include <fpdf_edit.h>
#include <fpdf_text.h>
#include <cmath>
#include <cstdio>
#include <fcntl.h>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

static std::u16string u16(const char* s) {
    std::u16string out;
    for (; *s; ++s) out.push_back(static_cast<unsigned char>(*s));
    return out;
}

static std::string narrow(const std::u16string& s) {
    std::string out;
    for (char16_t c : s) out.push_back(c < 128 ? static_cast<char>(c) : '?');
    return out;
}

static std::string objectText(FPDF_PAGEOBJECT obj, FPDF_TEXTPAGE tp) {
    unsigned long need = FPDFTextObj_GetText(obj, tp, nullptr, 0);
    if (need <= 2) return {};
    std::vector<FPDF_WCHAR> buf(need / 2 + 1);
    unsigned long written = FPDFTextObj_GetText(obj, tp, buf.data(), need);
    std::u16string text(reinterpret_cast<const char16_t*>(buf.data()), written / 2);
    while (!text.empty() && text.back() == 0) text.pop_back();
    return narrow(text);
}

// The heading object's bounds, size and fill colour (as ARGB) in |doc|.
static bool heading(FPDF_DOCUMENT doc,
                    float* l, float* b, float* r, float* t, float* size,
                    int* argb) {
    FPDF_PAGE page = FPDF_LoadPage(doc, 0);
    if (!page) return false;
    FPDF_TEXTPAGE tp = FPDFText_LoadPage(page);
    if (!tp) {
        FPDF_ClosePage(page);
        return false;
    }

    bool found = false;
    const int count = FPDFPage_CountObjects(page);
    for (int i = 0; i < count; ++i) {
        FPDF_PAGEOBJECT obj = FPDFPage_GetObject(page, i);
        if (!obj || FPDFPageObj_GetType(obj) != FPDF_PAGEOBJ_TEXT) continue;
        if (objectText(obj, tp).find("KOFORIDUA") == std::string::npos) continue;
        if (!FPDFPageObj_GetBounds(obj, l, b, r, t)) continue;
        *size = 0.0f;
        FPDFTextObj_GetFontSize(obj, size);
        unsigned int cr = 0;
        unsigned int cg = 0;
        unsigned int cb = 0;
        unsigned int ca = 255;
        *argb = 0;
        if (FPDFPageObj_GetFillColor(obj, &cr, &cg, &cb, &ca)) {
            *argb = static_cast<int>((ca << 24) | (cr << 16) | (cg << 8) | cb);
        }
        found = true;
        break;
    }

    FPDFText_ClosePage(tp);
    FPDF_ClosePage(page);
    return found;
}

static std::string describe(int argb) {
    char text[16];
    std::snprintf(text, sizeof(text), "0x%08X", static_cast<unsigned int>(argb));
    return text;
}

int main(int argc, char** argv) {
    // args: input.pdf output.pdf
    if (argc < 3) {
        std::fprintf(stderr, "usage: inplace_style_test in.pdf out.pdf\n");
        return 64;
    }
    FPDF_InitLibrary();

    const char* input = argv[1];
    const char* output = argv[2];

    int fd = open(input, O_RDONLY);
    if (fd < 0) {
        std::printf("FAIL: cannot open %s\n", input);
        return 1;
    }
    struct stat st {};
    fstat(fd, &st);
    EditingDocument doc(fd, 0, st.st_size);

    float l = 0, b = 0, r = 0, t = 0, size = 0;
    int originalColor = 0;
    if (!heading(doc.docPtr(), &l, &b, &r, &t, &size, &originalColor)) {
        std::printf("FAIL: heading object not found\n");
        return 1;
    }

    // The editor's start text and colour come from these two calls.
    const std::u16string expected =
        TextMutation::lineText(TextMutation::linePieces(&doc, 0, l, b, r, t));
    const int reportedColor = TextMutation::lineFillColor(&doc, 0, l, b, r, t);
    std::printf("original: colour=%s reported=%s width=%.2f height=%.2f size=%.2f pt text='%s'\n",
                describe(originalColor).c_str(), describe(reportedColor).c_str(),
                r - l, t - b, size, narrow(expected).c_str());
    if (expected.find(u16("KOFORIDUA")) == std::u16string::npos) {
        std::printf("FAIL: the heading text was not read\n");
        return 1;
    }
    if (reportedColor != originalColor) {
        std::printf("FAIL: lineFillColor does not report the object's colour\n");
        return 1;
    }

    // Colour only: forceReplace = false, no size override, no font handle.
    const int red = static_cast<int>(0xFFFF0000u);
    const int applied = TextMutation::editLine(
        &doc, 0, l, b, r, t, expected, expected,
        FPDF_FONT(), 0.0f, red, nullptr, false, 0, 0);
    std::printf("editLine (colour, in place) -> %d (0 = OK)\n", applied);
    if (applied != TextMutation::LINE_EDIT_OK) {
        std::printf("FAIL: the colour change could not be applied in place\n");
        return 1;
    }

    unlink(output);
    if (!Save::saveAsCopy(&doc, output)) {
        std::printf("FAIL: saveAsCopy\n");
        return 1;
    }

    FPDF_DOCUMENT saved = FPDF_LoadDocument(output, nullptr);
    if (!saved) {
        std::printf("FAIL: the saved copy does not reopen\n");
        return 1;
    }
    float nl = 0, nb = 0, nr = 0, nt = 0, nsize = 0;
    int savedColor = 0;
    if (!heading(saved, &nl, &nb, &nr, &nt, &nsize, &savedColor)) {
        std::printf("FAIL: the heading is not in the saved copy\n");
        FPDF_CloseDocument(saved);
        return 1;
    }
    const float widthDelta = std::fabs((nr - nl) - (r - l));
    const float heightDelta = std::fabs((nt - nb) - (t - b));
    const float leftDelta = std::fabs(nl - l);
    const float sizeDelta = std::fabs(nsize - size);
    FPDF_CloseDocument(saved);
    std::printf("after colour: colour=%s width delta=%.2f height delta=%.2f "
                "left delta=%.2f size delta=%.2f\n",
                describe(savedColor).c_str(), widthDelta, heightDelta, leftDelta, sizeDelta);

    if (savedColor != red) {
        std::printf("FAIL: the colour change did not reach the saved copy\n");
        return 1;
    }
    // Same text in place keeps the same glyphs, so its bounds cannot move. A
    // recreated object in another font would change the text width.
    if (widthDelta > 0.5f || heightDelta > 0.5f || leftDelta > 0.5f) {
        std::printf("FAIL: the object was recreated instead of recoloured\n");
        return 1;
    }
    if (sizeDelta > 0.01f) {
        std::printf("FAIL: the in-place colour change altered the point size\n");
        return 1;
    }

    // Undo: the same in-place call with the colour the page had.
    const int undone = TextMutation::editLine(
        &doc, 0, l, b, r, t, expected, expected,
        FPDF_FONT(), 0.0f, originalColor, nullptr, false, 0, 0);
    std::printf("editLine (undo colour, in place) -> %d (0 = OK)\n", undone);
    if (undone != TextMutation::LINE_EDIT_OK) {
        std::printf("FAIL: undo could not restore the colour\n");
        return 1;
    }

    unlink(output);
    if (!Save::saveAsCopy(&doc, output)) {
        std::printf("FAIL: saveAsCopy (undo)\n");
        return 1;
    }

    FPDF_DOCUMENT undoneDoc = FPDF_LoadDocument(output, nullptr);
    if (!undoneDoc) {
        std::printf("FAIL: the undone copy does not reopen\n");
        return 1;
    }
    float ul = 0, ub = 0, ur = 0, ut = 0, usize = 0;
    int undoneColor = 0;
    if (!heading(undoneDoc, &ul, &ub, &ur, &ut, &usize, &undoneColor)) {
        std::printf("FAIL: the heading is not in the undone copy\n");
        FPDF_CloseDocument(undoneDoc);
        return 1;
    }
    FPDF_CloseDocument(undoneDoc);
    std::printf("after undo: colour=%s (original %s) width=%.2f size=%.2f\n",
                describe(undoneColor).c_str(), describe(originalColor).c_str(),
                ur - ul, usize);

    if (undoneColor != originalColor) {
        std::printf("FAIL: undo did not restore the page's original colour\n");
        return 1;
    }
    if (std::fabs(usize - size) > 0.01f) {
        std::printf("FAIL: undo altered the point size\n");
        return 1;
    }
    std::printf("PASS: colour changes stay in place and undo restores the colour\n");
    return 0;
}
