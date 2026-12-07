package com.universal.messenger.user;

/** Blocking between the viewer and another user, from the viewer's point of view. */
public record BlockStatus(boolean blockedByMe, boolean blockedMe) {

    public static final BlockStatus NONE = new BlockStatus(false, false);

    public boolean any() {
        return blockedByMe || blockedMe;
    }
}
