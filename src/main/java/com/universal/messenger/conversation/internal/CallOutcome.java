package com.universal.messenger.conversation.internal;

/**
 * How a call ended. COMPLETED: answered, then hung up. MISSED: rang out unanswered.
 * DECLINED: the callee refused. CANCELED: the caller gave up before an answer.
 * FAILED: the connection between the two browsers could not be established or was lost.
 */
public enum CallOutcome { COMPLETED, MISSED, DECLINED, CANCELED, FAILED }
