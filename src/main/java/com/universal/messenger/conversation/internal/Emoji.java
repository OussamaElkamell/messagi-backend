package com.universal.messenger.conversation.internal;

/** Tells an emoji from any other text, so a reaction can't carry words. */
final class Emoji {

    private static final int MAX_LENGTH = 32;

    private Emoji() {
    }

    static boolean isEmoji(String s) {
        return s != null && !s.isEmpty() && s.length() <= MAX_LENGTH && s.codePoints().anyMatch(Emoji::symbol)
                && s.codePoints().allMatch(c -> symbol(c) || joiner(c));
    }

    private static boolean symbol(int c) {
        return (c >= 0x1F000 && c <= 0x1FAFF) || (c >= 0x2190 && c <= 0x2BFF)
                || c == 0x203C || c == 0x2049 || c == 0x2122 || c == 0x2139 || c == 0x3030 || c == 0x303D
                || c == 0x3297 || c == 0x3299 || c == 0xA9 || c == 0xAE;
    }

    /** Zero-width joiner, "show as emoji", keycap, and the letters inside flags such as Scotland's. */
    private static boolean joiner(int c) {
        return c == 0x200D || c == 0xFE0F || c == 0x20E3 || (c >= 0xE0020 && c <= 0xE007F);
    }
}
