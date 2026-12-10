#ifndef EDITING_DOCUMENT_H
#define EDITING_DOCUMENT_H

#include <cstdint>
#include <fpdfview.h>
#include <vector>

class EditingDocument {
public:
    EditingDocument(int fd, long offset, long length);
    ~EditingDocument();

    FPDF_DOCUMENT docPtr() const { return doc_; }
    int pageCount() const;
    FPDF_PAGE loadPage(int index) const;
    void closePage(FPDF_PAGE page) const;

    // FPDFText_LoadFont does not copy the font bytes: PDFium keeps the pointer
    // and reads it for the life of the document. Keep a copy here so the data
    // outlives the JNI call that supplied it.
    const uint8_t* retainFontData(const std::vector<uint8_t>& data) {
        fontData_.push_back(data);
        return fontData_.back().data();
    }

    // No copying — unique ownership
    EditingDocument(const EditingDocument&) = delete;
    EditingDocument& operator=(const EditingDocument&) = delete;

private:
    // FPDF_FILEACCESS callback: reads |size| bytes at |pos| of the opened file.
    static int ReadBlock(void* param, unsigned long pos,
                         unsigned char* buffer, unsigned long size);

    FPDF_DOCUMENT doc_ = nullptr;
    int fd_ = -1;
    long offset_ = 0;
    long length_ = 0;
    // Backing store for every font handed to FPDFText_LoadFont.
    std::vector<std::vector<uint8_t>> fontData_;
};

#endif // EDITING_DOCUMENT_H
