package io.openaev.service.user_events;

/**
 * Event published when a user must receive a password setup or reset email.
 *
 * @param newAccount true when the account was just created and has no password yet, which the email
 *     says in its own words: its recipient never asked for anything.
 */
public record UserPasswordSetupRequestedEvent(String email, String lang, boolean newAccount) {}
