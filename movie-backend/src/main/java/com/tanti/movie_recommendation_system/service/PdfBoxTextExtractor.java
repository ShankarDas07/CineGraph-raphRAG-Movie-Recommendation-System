package com.tanti.movie_recommendation_system.service;

import java.io.IOException;

import com.tanti.movie_recommendation_system.config.IndexingProperties;
import com.tanti.movie_recommendation_system.exception.BadRequestException;
import com.tanti.movie_recommendation_system.indexing.TextExtractor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Service;

/** Local text extraction with Apache PDFBox. Makes no external calls. */
@Slf4j
@Service
@RequiredArgsConstructor
public class PdfBoxTextExtractor implements TextExtractor {

    private static final int MAX_CHARS = 5_000_000;
    private static final int MIN_LETTERS = 20;

    private final IndexingProperties props;

    @Override
    public ExtractedText extract(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            if (doc.isEncrypted() && !doc.getCurrentAccessPermission().canExtractContent()) {
                throw new BadRequestException("The PDF is protected and its text cannot be extracted.");
            }
            int pages = doc.getNumberOfPages();
            if (pages == 0) {
                throw new BadRequestException("Invalid PDF format: the document has no pages.");
            }
            if (pages > props.maxPages()) {
                throw new BadRequestException("The PDF has " + pages + " pages; the maximum is " + props.maxPages() + ".");
            }
            String text = new PDFTextStripper().getText(doc);
            if (text.length() > MAX_CHARS) {
                throw new BadRequestException("The PDF contains too much text to process safely.");
            }
            long letters = text.chars().filter(Character::isLetterOrDigit).count();
            if (letters < MIN_LETTERS) {
                throw new BadRequestException("The uploaded PDF does not contain readable text "
                        + "(it may be scanned or image-only). OCR is not supported.");
            }
            log.info("PDF text extracted: {} pages, {} characters", pages, text.length());
            return new ExtractedText(text, pages);
        } catch (InvalidPasswordException e) {
            throw new BadRequestException("The PDF is password-protected and cannot be processed.");
        } catch (IOException | RuntimeException e) {
            if (e instanceof BadRequestException b) {
                throw b;
            }
            log.warn("PDF could not be read: {}", e.getMessage());
            throw new BadRequestException("Invalid PDF format: the file is corrupted or could not be read.");
        }
    }
}
