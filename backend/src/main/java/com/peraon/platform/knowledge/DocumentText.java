package com.peraon.platform.knowledge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

final class DocumentText {
    private static final int MAX_CHUNKS = 400;
    private static final int CHUNK_CHARS = 900;
    private static final int OVERLAP = 100;

    private DocumentText() {}

    static List<Chunk> read(Path file, String filename) throws IOException {
        String name = filename.toLowerCase(Locale.ROOT);
        List<Chunk> chunks = new ArrayList<>();
        if (name.endsWith(".pdf")) {
            try (var pdf = Loader.loadPDF(file.toFile())) {
                if (pdf.getNumberOfPages() > 500) throw new IOException("PDF 超过 500 页，请拆分后重新上传");
                var stripper = new PDFTextStripper();
                for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
                    stripper.setStartPage(page);
                    stripper.setEndPage(page);
                    add(chunks, stripper.getText(pdf), page);
                }
            }
        } else if (name.endsWith(".docx")) {
            try (InputStream input = Files.newInputStream(file); XWPFDocument word = new XWPFDocument(input);
                 XWPFWordExtractor extractor = new XWPFWordExtractor(word)) {
                add(chunks, extractor.getText(), null);
            }
        } else if (name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".csv")) {
            if (Files.size(file) > 2_000_000) throw new IOException("文本文件超过 2 MB，请拆分后重新上传");
            add(chunks, Files.readString(file, StandardCharsets.UTF_8), null);
        } else {
            throw new UnsupportedOperationException("此格式仅供下载。知识检索支持文本型 PDF、DOCX、TXT、MD 和 CSV。");
        }
        if (chunks.isEmpty()) throw new IOException("未提取到文字。扫描件请上传带文字层的 PDF。");
        return chunks;
    }

    private static void add(List<Chunk> chunks, String text, Integer page) throws IOException {
        String normalized = text.replace("\u0000", "").replace("\uFEFF", "").replaceAll("\\s+", " ").strip();
        for (int start = 0; start < normalized.length();) {
            if (chunks.size() >= MAX_CHUNKS) throw new IOException("资料文本过长，请拆成更小的资料");
            int end = Math.min(start + CHUNK_CHARS, normalized.length());
            if (end < normalized.length() && Character.isHighSurrogate(normalized.charAt(end - 1))) end--;
            chunks.add(new Chunk(page, normalized.substring(start, end)));
            if (end == normalized.length()) break;
            start = end - OVERLAP;
            if (Character.isLowSurrogate(normalized.charAt(start))) start++;
        }
    }

    record Chunk(Integer page, String text) {}
}
