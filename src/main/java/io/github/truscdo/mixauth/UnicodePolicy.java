package io.github.truscdo.mixauth;

/**
 * Policy controlling whether non-ASCII (Unicode) usernames or passwords are allowed.
 */
public enum UnicodePolicy {
    /** Allow both new and existing Unicode entries (after safety filtering). */
    ALLOW,
    /** Allow only existing legacy Unicode entries, while blocking new ones. */
    LEGACY_ONLY,
    /** Block all Unicode entries and allow only printable ASCII. */
    BLOCK
}
