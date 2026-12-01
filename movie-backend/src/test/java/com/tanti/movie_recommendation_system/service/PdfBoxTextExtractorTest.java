package com.tanti.movie_recommendation_system.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.tanti.movie_recommendation_system.config.IndexingProperties;
import com.tanti.movie_recommendation_system.exception.BadRequestException;
import com.tanti.movie_recommendation_system.indexing.MovieRecordParser;
import com.tanti.movie_recommendation_system.indexing.MovieValidator;
import com.tanti.movie_recommendation_system.indexing.PdfUploadChecks;
import com.tanti.movie_recommendation_system.indexing.TextExtractor;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

/** Real PDFBox round trips: PDFs are generated in memory, nothing external is called. */
class PdfBoxTextExtractorTest {

    private final IndexingProperties props = new IndexingProperties(10, 10_485_760L, 5, 5000, 1888, 5, 300, 2000, 3072,
            3, 0, 0, 120_000, 900, true, "", true, new IndexingProperties.Quota(0, 0, 0));
    private final PdfBoxTextExtractor extractor = new PdfBoxTextExtractor(props);

    private static byte[] pdf(List<String> lines, int linesPerPage, String userPassword) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int start = 0; start < Math.max(1, lines.size()); start += linesPerPage) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    if (!lines.isEmpty()) {
                        cs.beginText();
                        cs.setFont(font, 10);
                        cs.setLeading(12);
                        cs.newLineAtOffset(40, 750);
                        for (String l : lines.subList(start, Math.min(lines.size(), start + linesPerPage))) {
                            cs.showText(l);
                            cs.newLine();
                        }
                        cs.endText();
                    }
                }
            }
            if (userPassword != null) {
                StandardProtectionPolicy p = new StandardProtectionPolicy("owner-secret", userPassword, new AccessPermission());
                p.setEncryptionKeyLength(128);
                doc.protect(p);
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static List<String> movieLines(int n) {
        java.util.ArrayList<String> l = new java.util.ArrayList<>();
        for (int i = 1; i <= n; i++) {
            l.addAll(List.of("Movie Title: Am\u00e9lie Part " + i, "Release Year: " + (2000 + i), "Director: Jean Dupont",
                    "Actors: Audrey One, Mathieu Two, Dominique Three", "Genres: Romance, Comedy", "Themes: Love, Chance",
                    "Awards: BAFTA (Best Film, Best Director)", "", "----------------------------------------", ""));
        }
        return l;
    }

    @Test
    void extractsTextAndAMovieMayContinueOnTheNextPage() throws Exception {
        byte[] bytes = pdf(movieLines(4), 14, null);   // 14 lines/page splits movies across pages
        PdfUploadChecks.check("movies.pdf", "application/pdf", bytes, props);
        TextExtractor.ExtractedText t = extractor.extract(bytes);
        assertTrue(t.pages() > 1);
        var result = new MovieValidator(props).validate(MovieRecordParser.parse(t.text()));
        assertTrue(result.ok(), result.report().summary());
        assertEquals(4, result.movies().size());
        assertEquals("Am\u00e9lie Part 1", result.movies().get(0).title());
        assertEquals(List.of("BAFTA (Best Film, Best Director)"), result.movies().get(0).awards());
    }

    @Test
    void rejectsPdfWithoutReadableText() throws Exception {
        BadRequestException e = assertThrows(BadRequestException.class, () -> extractor.extract(pdf(List.of(), 10, null)));
        assertTrue(e.getMessage().contains("readable text"));
    }

    @Test
    void rejectsCorruptedPdf() {
        byte[] corrupted = "%PDF-1.7\n1 0 obj << /Broken true >> garbage garbage".getBytes(StandardCharsets.US_ASCII);
        assertThrows(BadRequestException.class, () -> extractor.extract(corrupted));
    }

    @Test
    void rejectsPasswordProtectedPdf() throws Exception {
        byte[] locked = pdf(movieLines(1), 20, "user-secret");
        BadRequestException e = assertThrows(BadRequestException.class, () -> extractor.extract(locked));
        assertTrue(e.getMessage().contains("password"));
    }

    @Test
    void rejectsPdfsOverThePageLimit() throws Exception {
        assertThrows(BadRequestException.class, () -> extractor.extract(pdf(movieLines(6), 5, null)));   // > 5 pages
    }

    @Test
    void textFileRenamedToPdfIsRejectedBySignatureCheck() {
        assertThrows(BadRequestException.class,
                () -> PdfUploadChecks.check("movies.pdf", "application/pdf", "Movie Title: X".getBytes(), props));
    }
}
