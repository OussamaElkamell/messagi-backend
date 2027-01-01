package com.universal.messenger.conversation.internal;

/**
 * Where one person stands in a group call. Everyone but RINGING and JOINED can still join while the call lasts.
 * MISSED: it rang out, or they were on another call. LEFT: they were in it and hung up or lost the connection.
 */
public enum GroupCallState { RINGING, JOINED, DECLINED, MISSED, LEFT }
