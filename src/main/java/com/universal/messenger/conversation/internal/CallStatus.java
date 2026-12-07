package com.universal.messenger.conversation.internal;

/** RINGING: the callee hasn't answered yet. ACTIVE: answered, media flowing. ENDED: final, see the outcome. */
public enum CallStatus { RINGING, ACTIVE, ENDED }
