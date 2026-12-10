#include "FontLoading.h"
#include <fpdf_edit.h>
#include <fpdfview.h>
#include <vector>

namespace FontLoading {

FPDF_FONT loadBundledFontFromBuffer(EditingDocument* doc, const std::u16string& /*fontName*/,
                                    const std::vector<uint8_t>& fontData) {
    if (!doc || !doc->docPtr() || fontData.empty()) return nullptr;

    // The bundled Liberation faces are TrueType. Load them as composite (CID)
    // fonts: a simple-font encoding only covered Latin-1 character codes, so a
    // replacement such as "Wörld" round-tripped through save as "Wÿrld". The
    // CID path builds a Unicode map that survives the write.
    // FPDFText_LoadFont copies the bytes, but keep the document's copy anyway so
    // the pointer is valid for as long as PDFium may read it.
    const uint8_t* retained = doc->retainFontData(fontData);
    if (!retained) return nullptr;
    return FPDFText_LoadFont(doc->docPtr(), retained,
                             static_cast<uint32_t>(fontData.size()),
                             FPDF_FONT_TRUETYPE, 1);
}

} // namespace FontLoading
