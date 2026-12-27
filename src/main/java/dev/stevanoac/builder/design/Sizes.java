package dev.stevanoac.builder.design;

import dev.stevanoac.builder.error.TooBigException;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds sizes in text, so a build that can't fit is stopped early. */
public final class Sizes {

    private static final String NUMBER = "(?<![\\d.,])(\\d{1,5})";
    private static final String UNIT = "(?:\\s*-?\\s*(?:blocks?|m|met(?:er|re)s?))?";
    private static final Pattern[] ASKED = {
            // 200x200, 200 by 200 by 50, but not "in 1850 by 2 brothers"
            Pattern.compile("(?!\\d{4,5}\\s+by\\s+\\d{1,2}\\b)" + NUMBER + UNIT + "\\s*(?:x|\u00d7|\\*|by)\\s*(\\d{1,5})\\b(?:" + UNIT + "\\s*(?:x|\u00d7|\\*|by)\\s*(\\d{1,5})\\b)?",
                    Pattern.CASE_INSENSITIVE),
            // 200 blocks wide, 200 tall
            Pattern.compile(NUMBER + UNIT + "[\\s-]*(?:wide|long|tall|high|deep|across|in (?:width|length|height|depth|diameter))\\b",
                    Pattern.CASE_INSENSITIVE),
            // height of 200
            Pattern.compile("\\b(?:width|length|height|depth|diameter|size)(?: of|:| is)?\\s+(\\d{1,5})\\b", Pattern.CASE_INSENSITIVE)};
    // Only numbers that are complete: more digits may still be on their way.
    private static final Pattern WRITTEN = Pattern.compile("\"(?:(size_[xyz])|[xyz][12])\"\\s*:\\s*(-?\\d+)(?=[,}\\s])");

    /** Longest piece of text WRITTEN needs, with some room for spaces. */
    public static final int OVERLAP = 60;

    private Sizes() {
    }

    /** The biggest size mentioned in a request, or 0. */
    public static int asked(String request) {
        int biggest = 0;
        // "Shrink it from 100x100 to 40x40" asks for 40.
        request = request.replaceAll("(?i)\\bfrom\\s+\\d[^.,]{0,30}?\\s+to\\s", " to ");
        for (Pattern pattern : ASKED) {
            for (Matcher matcher = pattern.matcher(request); matcher.find(); ) {
                for (int i = 1; i <= matcher.groupCount(); i++) {
                    if (matcher.group(i) != null) {
                        biggest = Math.max(biggest, Integer.parseInt(matcher.group(i)));
                    }
                }
            }
        }
        return biggest;
    }

    /** Checks the sizes and positions in a piece of an unfinished design. */
    public static void check(String piece, int maxSize) throws TooBigException {
        for (Matcher matcher = WRITTEN.matcher(piece); matcher.find(); ) {
            String number = matcher.group(2);
            // Positions start at 0, so the last one allowed is one less than the size.
            int size = number.length() > 9 ? Integer.MAX_VALUE : Integer.parseInt(number) + (matcher.group(1) == null ? 1 : 0);
            if (size > maxSize) {
                throw new TooBigException(size, maxSize);
            }
        }
    }
}
