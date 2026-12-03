// Host test for a bold or italic formatting change: TextMutation::editLine with
// a +1 style delta must draw the style onto the line's OWN text object, so the
// PDF's embedded font (its typeface) is kept. Recreating the line in a bundled
// Liberation Bold face was what replaced the document's font.
//
// Bold is a fill AND stroke of the same glyphs (same font handle, same bounds,
// only the ink grows); italic is a shear of the object matrix (the top leans
// right, the baseline origin stays). A -1 delta is the exact opposite, so undo
// restores the line: same bounds, same render mode, same ink.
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

namespace {

struct Heading {
    float left = 0;
    float bottom = 0;
    float right = 0;
    float top = 0;
    float size = 0;
    FPDF_FONT font = nullptr;
    int renderMode = -1;
};

// The "KOFORIDUA" heading on page 0 of |doc|, or false when it is missing.
bool findHeading(FPDF_DOCUMENT doc, Heading* out) {
    FPDF_PAGE page = FPDF_LoadPage(doc, 0);
    if (!page) return false;
    FPDF_TEXTPAGE tp = FPDFText_LoadPage(page);
    if (!tp) {
        FPDF_ClosePage(page);
        return false;
    }

    bool found = false;
    const int count = FPDFPage_CountObjects(page);
    for (int i = 0; i < count && !found; ++i) {
        FPDF_PAGEOBJECT obj = FPDFPage_GetObject(page, i);
        if (!obj || FPDFPageObj_GetType(obj) != FPDF_PAGEOBJ_TEXT) continue;

        const unsigned long needed = FPDFTextObj_GetText(obj, tp, nullptr, 0);
        if (needed <= sizeof(FPDF_WCHAR)) continue;
        std::vector<FPDF_WCHAR> buffer(needed / sizeof(FPDF_WCHAR) + 1);
        const unsigned long written =
            FPDFTextObj_GetText(obj, tp, buffer.data(), needed);
        if (written == 0) continue;

        std::u16string text(reinterpret_cast<const char16_t*>(buffer.data()),
                            written / sizeof(FPDF_WCHAR));
        bool matches = false;
        for (size_t c = 0; c + 8 < text.size(); ++c) {
            if (text.compare(c, 9, u"KOFORIDUA") == 0) {
                matches = true;
                break;
            }
        }
        if (!matches) continue;
        if (!FPDFPageObj_GetBounds(obj, &out->left, &out->bottom,
                                   &out->right, &out->top)) {
            continue;
        }
        out->size = 0.0f;
        FPDFTextObj_GetFontSize(obj, &out->size);
        out->font = FPDFTextObj_GetFont(obj);
        out->renderMode = static_cast<int>(FPDFTextObj_GetTextRenderMode(obj));
        found = true;
    }

    FPDFText_ClosePage(tp);
    FPDF_ClosePage(page);
    return found;
}

// Dark pixels on page 0: a bold line covers more ink than the regular one.
int pageInk(FPDF_DOCUMENT doc) {
    FPDF_PAGE page = FPDF_LoadPage(doc, 0);
    if (!page) return -1;
    const int width = 900;
    const int height = 400;
    FPDF_BITMAP bitmap = FPDFBitmap_Create(width, height, 0);
    FPDFBitmap_FillRect(bitmap, 0, 0, width, height, 0xFFFFFFFF);
    FPDF_RenderPageBitmap(bitmap, page, 0, 0, width, height, 0, 0);
    const unsigned char* data =
        static_cast<const unsigned char*>(FPDFBitmap_GetBuffer(bitmap));
    const int stride = FPDFBitmap_GetStride(bitmap);
    int ink = 0;
    for (int y = 0; y < height; ++y) {
        for (int x = 0; x < width; ++x) {
            const unsigned char* p = data + y * stride + x * 4;
            if (p[0] < 200 || p[1] < 200 || p[2] < 200) ++ink;
        }
    }
    FPDFBitmap_Destroy(bitmap);
    FPDF_ClosePage(page);
    return ink;
}

// The bold stroke width the heading carries, or 0 when it has none.
float headingStrokeWidth(FPDF_DOCUMENT doc) {
    FPDF_PAGE page = FPDF_LoadPage(doc, 0);
    if (!page) return 0.0f;
    float width = 0.0f;
    const int count = FPDFPage_CountObjects(page);
    for (int i = 0; i < count; ++i) {
        FPDF_PAGEOBJECT obj = FPDFPage_GetObject(page, i);
        if (!obj || FPDFPageObj_GetType(obj) != FPDF_PAGEOBJ_TEXT) continue;
        if (FPDFTextObj_GetTextRenderMode(obj) != FPDF_TEXTRENDERMODE_FILL_STROKE) {
            continue;
        }
        FPDFPageObj_GetStrokeWidth(obj, &width);
        if (width > 0.0f) break;
    }
    FPDF_ClosePage(page);
    return width;
}

std::u16string u16(const char* s) {
    std::u16string out;
    for (; *s; ++s) out.push_back(static_cast<unsigned char>(*s));
    return out;
}

} // namespace

// Runs with the library already initialised. The EditingDocument must be gone
// before FPDF_DestroyLibrary(), so every path returns through main().
static int runTest(const char* input, const char* output) {
    if (!input || !output) {
        std::printf("usage: faux_style_test <in.pdf> <out.pdf>\n");
        return 2;
    }
    int fd = open(input, O_RDONLY);
    struct stat st {};
    if (fd < 0 || fstat(fd, &st) != 0) {
        std::printf("FAIL: cannot open %s\n", input);
        return 1;
    }

    EditingDocument doc(fd, 0, st.st_size);
    FPDF_DOCUMENT raw = doc.docPtr();
    Heading before;
    if (!raw || !findHeading(raw, &before)) {
        std::printf("FAIL: the heading is not in %s\n", input);
        return 1;
    }
    const int baseInk = pageInk(raw);
    std::printf("heading: bounds=%.2f,%.2f,%.2f,%.2f size=%.1f ink=%d tr=%d\n",
                before.left, before.bottom, before.right, before.top,
                before.size, baseInk, before.renderMode);

    const std::u16string expected = TextMutation::lineText(
        TextMutation::linePieces(&doc, 0, before.left - 4, before.bottom - 4,
                                 before.right + 4, before.top + 4));
    const int numBold = TextMutation::editLine(
        &doc, 0, before.left - 4, before.bottom - 4, before.right + 4, before.top + 4,
        expected, expected, nullptr, 0.0f, 0, nullptr, false, 1, 0);
    std::printf("editLine (bold, +1) -> %d (0 = OK)\n", numBold);
    if (numBold != TextMutation::LINE_EDIT_OK) {
        std::printf("FAIL: the bold change could not be applied in place\n");
        return 1;
    }

    Heading bolded;
    if (!findHeading(raw, &bolded)) {
        std::printf("FAIL: the heading vanished after the bold change\n");
        return 1;
    }
    const int boldInk = pageInk(raw);
    std::printf("after bold: ink=%d (was %d) tr=%d font kept=%d bounds delta=%.2f\n",
                boldInk, baseInk, bolded.renderMode, bolded.font == before.font,
                std::fabs(bolded.left - before.left) + std::fabs(bolded.right - before.right));
    if (bolded.font != before.font) {
        std::printf("FAIL: the bold change replaced the PDF's font\n");
        return 1;
    }
    if (bolded.renderMode != FPDF_TEXTRENDERMODE_FILL_STROKE) {
        std::printf("FAIL: the bold change did not stroke the glyphs\n");
        return 1;
    }
    if (boldInk < baseInk * 1.05f) {
        std::printf("FAIL: the bold change did not thicken the text\n");
        return 1;
    }
    if (std::fabs(bolded.left - before.left) > 0.5f ||
        std::fabs(bolded.right - before.right) > 0.5f) {
        std::printf("FAIL: the bold change moved the glyphs\n");
        return 1;
    }

    unlink(output);
    FPDF_DOCUMENT saved = nullptr;
    {
        // Save through the app's own path, then read the copy back.
        if (!Save::saveAsCopy(&doc, output)) {
            std::printf("FAIL: saveAsCopy (bold)\n");
                return 1;
        }
    }
    saved = FPDF_LoadDocument(output, nullptr);
    Heading savedBold;
    if (!saved || !findHeading(saved, &savedBold)) {
        std::printf("FAIL: the heading is not in the saved copy\n");
        if (saved) FPDF_CloseDocument(saved);
        return 1;
    }
    const int savedInk = pageInk(saved);
    const float strokeWidth = headingStrokeWidth(saved);
    std::printf("saved bold: ink=%d tr=%d stroke=%.2f\n",
                savedInk, savedBold.renderMode, strokeWidth);
    FPDF_CloseDocument(saved);
    if (savedBold.renderMode != FPDF_TEXTRENDERMODE_FILL_STROKE) {
        std::printf("FAIL: the bold did not reach the saved copy\n");
        return 1;
    }
    if (strokeWidth <= 0.0f) {
        std::printf("FAIL: the saved copy lost the stroke width\n");
        return 1;
    }

    // Undo: -1 removes exactly what +1 added.
    const int unBold = TextMutation::editLine(
        &doc, 0, before.left - 4, before.bottom - 4, before.right + 4, before.top + 4,
        expected, expected, nullptr, 0.0f, 0, nullptr, false, -1, 0);
    Heading unbolded;
    if (unBold != TextMutation::LINE_EDIT_OK || !findHeading(raw, &unbolded)) {
        std::printf("FAIL: undo could not remove the bold\n");
        return 1;
    }
    const int undoneInk = pageInk(raw);
    std::printf("after undo: ink=%d (was %d) tr=%d\n",
                undoneInk, baseInk, unbolded.renderMode);
    if (unbolded.renderMode != FPDF_TEXTRENDERMODE_FILL) {
        std::printf("FAIL: undo left the glyphs stroked\n");
        return 1;
    }
    if (undoneInk > baseInk * 1.02f) {
        std::printf("FAIL: undo kept the extra bold ink\n");
        return 1;
    }
    if (unbolded.font != before.font) {
        std::printf("FAIL: undo replaced the PDF's font\n");
        return 1;
    }

    // Italic: +1 shears the object, -1 undoes the shear exactly.
    const int italic = TextMutation::editLine(
        &doc, 0, before.left - 4, before.bottom - 4, before.right + 4, before.top + 4,
        expected, expected, nullptr, 0.0f, 0, nullptr, false, 0, 1);
    Heading slanted;
    if (italic != TextMutation::LINE_EDIT_OK || !findHeading(raw, &slanted)) {
        std::printf("FAIL: the italic change could not be applied in place\n");
        return 1;
    }
    std::printf("after italic: bounds=%.2f,%.2f,%.2f,%.2f left delta=%.2f right delta=%.2f\n",
                slanted.left, slanted.bottom, slanted.right, slanted.top,
                slanted.left - before.left, slanted.right - before.right);
    if (slanted.font != before.font) {
        std::printf("FAIL: the italic change replaced the PDF's font\n");
        return 1;
    }
    if (std::fabs(slanted.left - before.left) > 0.5f ||
        slanted.right - before.right < 0.5f) {
        std::printf("FAIL: the italic change did not lean the glyphs right\n");
        return 1;
    }

    unlink(output);
    if (!Save::saveAsCopy(&doc, output)) {
        std::printf("FAIL: saveAsCopy (italic)\n");
        return 1;
    }
    saved = FPDF_LoadDocument(output, nullptr);
    Heading savedItalic;
    if (!saved || !findHeading(saved, &savedItalic)) {
        std::printf("FAIL: the heading is not in the saved italic copy\n");
        if (saved) FPDF_CloseDocument(saved);
        return 1;
    }
    const float savedRightDelta = savedItalic.right - before.right;
    const float savedLeftDelta = savedItalic.left - before.left;
    std::printf("saved italic: left delta=%.2f right delta=%.2f\n",
                savedLeftDelta, savedRightDelta);
    FPDF_CloseDocument(saved);
    if (savedLeftDelta < -0.5f || savedLeftDelta > 0.5f ||
        savedRightDelta < 0.5f) {
        std::printf("FAIL: the italic did not reach the saved copy\n");
        return 1;
    }

    const int unItalic = TextMutation::editLine(
        &doc, 0, before.left - 4, before.bottom - 4, before.right + 4, before.top + 4,
        expected, expected, nullptr, 0.0f, 0, nullptr, false, 0, -1);
    Heading unSlanted;
    if (unItalic != TextMutation::LINE_EDIT_OK || !findHeading(raw, &unSlanted)) {
        std::printf("FAIL: undo could not remove the italic\n");
        return 1;
    }
    const float restoreDelta =
        std::fabs(unSlanted.left - before.left) + std::fabs(unSlanted.right - before.right) +
        std::fabs(unSlanted.top - before.top) + std::fabs(unSlanted.bottom - before.bottom);
    std::printf("after undo italic: bounds=%.2f,%.2f,%.2f,%.2f restore delta=%.3f\n",
                unSlanted.left, unSlanted.bottom, unSlanted.right, unSlanted.top,
                restoreDelta);
    if (restoreDelta > 0.05f) {
        std::printf("FAIL: undo did not restore the original geometry\n");
        return 1;
    }
    if (unSlanted.font != before.font) {
        std::printf("FAIL: undo replaced the PDF's font\n");
        return 1;
    }

    std::printf("PASS: bold and italic keep the PDF's font and undo restores the line\n");
    return 0;
}
int main(int argc, char** argv) {
    FPDF_InitLibrary();
    const int status = runTest(argc > 1 ? argv[1] : nullptr,
                               argc > 2 ? argv[2] : nullptr);
    FPDF_DestroyLibrary();
    return status;
}
