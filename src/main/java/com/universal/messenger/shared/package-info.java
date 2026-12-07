/**
 * Cross-cutting building blocks shared by every module: identifiers, the base entity,
 * the API response and error model, security helpers, rate limiting and audit events.
 * <p>
 * Declared OPEN so that other modules may use its sub-packages directly.
 */
@org.springframework.modulith.ApplicationModule(
        displayName = "Shared Kernel",
        type = org.springframework.modulith.ApplicationModule.Type.OPEN)
package com.universal.messenger.shared;
