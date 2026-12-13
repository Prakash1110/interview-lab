package com.example.interview;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ResumeController {
    @PostMapping("/api/resumes/extract")
    Map<String, String> extract(@RequestParam("file") MultipartFile file) {
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        if (file.isEmpty() || !(name.endsWith(".pdf") || name.endsWith(".docx") || name.endsWith(".txt"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Upload a PDF, DOCX, or UTF-8 TXT résumé.");
        }
        String text;
        try {
            if (name.endsWith(".pdf")) {
                try (var document = Loader.loadPDF(file.getBytes())) {
                    text = new PDFTextStripper().getText(document);
                }
            } else if (name.endsWith(".docx")) {
                try (var input = file.getInputStream();
                     var document = new XWPFDocument(input);
                     var extractor = new XWPFWordExtractor(document)) {
                    text = extractor.getText();
                }
            } else {
                text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.getBytes())).toString();
            }
        } catch (IOException | IllegalArgumentException | org.apache.poi.ooxml.POIXMLException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The file could not be read. You can paste the résumé text instead.");
        }
        text = text.replace("\u0000", "").strip();
        if (text.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No text was found. Paste the text if the résumé is a scanned image.");
        }
        return Map.of("text", text);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ProblemDetail uploadTooLarge() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.PAYLOAD_TOO_LARGE, "Choose a file no larger than 10 MB.");
    }
}
