package com.peraon.platform.ai.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TextChunker {
    public static final int DEFAULT_CHUNK_SIZE = 800;
    public static final int DEFAULT_OVERLAP = 100;

    private static final Pattern MD_HEADING = Pattern.compile("^(#{1,4})\\s+(.+)$");
    private static final Pattern NUM_HEADING = Pattern.compile("^(\\d+(?:\\.\\d+){0,2}|[一二三四五六七八九十]+、|第[一二三四五六七八九十\\d]+[章节条])\\s+(.{1,60})$");

    private TextChunker() {}

    public record Chunk(String headingPath, Integer pageNo, int chunkIndex, String content) {}

    public static List<Chunk> chunk(String text, Integer pageNo) {
        return chunk(text, pageNo, DEFAULT_CHUNK_SIZE, DEFAULT_OVERLAP);
    }

    public static List<Chunk> chunk(String text, Integer pageNo, int maxChars, int overlap) {
        if (text == null || text.isBlank()) return List.of();
        String cleaned = text.replace("\u0000", "").replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = cleaned.split("\n");

        List<Section> sections = new ArrayList<>();
        String[] headingStack = new String[4];
        StringBuilder currentBody = new StringBuilder();
        String currentPath = "";

        for (String rawLine : lines) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                if (!currentBody.isEmpty()) currentBody.append("\n");
                continue;
            }
            HeadingMatch hm = matchHeading(line);
            if (hm != null) {
                if (!currentBody.isEmpty()) {
                    sections.add(new Section(currentPath, currentBody.toString().strip()));
                    currentBody.setLength(0);
                }
                int levelIdx = Math.max(0, Math.min(hm.level() - 1, 3));
                headingStack[levelIdx] = hm.title();
                for (int i = levelIdx + 1; i < headingStack.length; i++) headingStack[i] = null;
                currentPath = buildPath(headingStack);
            } else {
                if (!currentBody.isEmpty()) currentBody.append("\n");
                currentBody.append(line);
            }
        }
        if (!currentBody.isEmpty()) {
            sections.add(new Section(currentPath, currentBody.toString().strip()));
        }

        List<Chunk> result = new ArrayList<>();
        int index = 0;
        for (Section sec : sections) {
            if (sec.body().isBlank()) continue;
            for (String piece : splitWithOverlap(sec.body(), maxChars, overlap)) {
                result.add(new Chunk(sec.headingPath().isBlank() ? null : sec.headingPath(), pageNo, index++, piece));
            }
        }
        return result;
    }

    static List<String> splitWithOverlap(String text, int maxChars, int overlap) {
        List<String> parts = new ArrayList<>();
        int len = text.length();
        if (len <= maxChars) {
            parts.add(text);
            return parts;
        }
        int safeOverlap = Math.max(0, Math.min(overlap, maxChars / 2));
        for (int start = 0; start < len;) {
            int end = Math.min(start + maxChars, len);
            if (end < len) {
                int breakAt = findBreakPoint(text, start, end);
                if (breakAt > start + maxChars / 2) end = breakAt;
                if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
            }
            String piece = text.substring(start, end).strip();
            if (!piece.isEmpty()) parts.add(piece);
            if (end >= len) break;
            start = Math.max(start + 1, end - safeOverlap);
            if (Character.isLowSurrogate(text.charAt(start))) start++;
        }
        return parts;
    }

    private static int findBreakPoint(String text, int start, int end) {
        for (int i = end - 1; i > start + (end - start) / 2; i--) {
            char c = text.charAt(i);
            if (c == '\n' || c == '。' || c == '；' || c == '.' || c == ';') {
                return i + 1;
            }
        }
        return end;
    }

    private static HeadingMatch matchHeading(String line) {
        if (line.length() > 80) return null;
        Matcher md = MD_HEADING.matcher(line);
        if (md.matches()) {
            return new HeadingMatch(md.group(1).length(), md.group(2).strip());
        }
        Matcher num = NUM_HEADING.matcher(line);
        if (num.matches()) {
            String prefix = num.group(1);
            int level = prefix.contains(".") ? Math.min(3, prefix.split("\\.").length) : 1;
            return new HeadingMatch(level, (prefix + " " + num.group(2)).strip());
        }
        return null;
    }

    private static String buildPath(String[] stack) {
        List<String> parts = new ArrayList<>();
        for (String s : stack) {
            if (s != null && !s.isBlank()) parts.add(s);
        }
        return String.join(" > ", parts);
    }

    private record HeadingMatch(int level, String title) {}
    private record Section(String headingPath, String body) {}
}
