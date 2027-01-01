package com.universal.messenger.push;

/** What a person wants on their devices. {@code showPreview} false hides what a message says. */
public record PushPreferences(boolean directMessages, boolean groupMessages, boolean calls, boolean showPreview) {

    public static final PushPreferences DEFAULT = new PushPreferences(true, true, true, true);
}
