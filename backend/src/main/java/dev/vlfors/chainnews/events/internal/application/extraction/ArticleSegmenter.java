package dev.vlfors.chainnews.events.internal.application.extraction;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Deterministically divides an article into sentence-sized evidence segments.
 */
public final class ArticleSegmenter {

    public static final String VERSION = "jdk-break-iterator-v1";

    public List<ArticleSegment> segment(ArticleForExtraction article) {
        Objects.requireNonNull(article, "article must not be null");

        var content = article.content();
        var iterator = BreakIterator.getSentenceInstance(Locale.forLanguageTag(article.language()));
        iterator.setText(content);

        var segments = new ArrayList<ArticleSegment>();
        var start = iterator.first();
        for (var end = iterator.next(); end != BreakIterator.DONE; start = end, end = iterator.next()) {
            var textStart = skipLeadingWhitespace(content, start, end);
            var textEnd = skipTrailingWhitespace(content, textStart, end);
            if (textStart == textEnd) {
                continue;
            }

            segments.add(new ArticleSegment(
                    "P%03d".formatted(segments.size() + 1), textStart, textEnd, content.substring(textStart, textEnd)));
        }
        return List.copyOf(segments);
    }

    private static int skipLeadingWhitespace(String content, int start, int end) {
        var result = start;
        while (result < end && Character.isWhitespace(content.charAt(result))) {
            result++;
        }
        return result;
    }

    private static int skipTrailingWhitespace(String content, int start, int end) {
        var result = end;
        while (result > start && Character.isWhitespace(content.charAt(result - 1))) {
            result--;
        }
        return result;
    }
}
