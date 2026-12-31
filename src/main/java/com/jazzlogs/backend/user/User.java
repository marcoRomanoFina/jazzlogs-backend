package com.jazzlogs.backend.user;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User {

    @Id
    @GeneratedValue
    private UUID id;

    /** The user's id at the auth provider (Clerk) — the token's subject. */
    @Column(name = "auth_user_id", nullable = false, unique = true)
    private String authUserId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserRole role;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserStatus status;

    private String displayName;

    private String firstName;

    private String lastName;

    private String email;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    private Instant lastLoginAt;

    public User(String authUserId, String email) {
        this.authUserId = authUserId;
        this.email = email;
        this.role = UserRole.USER;
        this.status = UserStatus.ACTIVE;
    }

    /**
     * Refreshes what the auth provider (Clerk) says about the user, from the
     * claims of the token they just came in with. Each value only overwrites
     * the stored one when present, so a token that lacks a claim never wipes it.
     *
     * @param email       the primary email address
     * @param username    their Clerk username — unique there, so it becomes the displayName
     * @param firstName   their first name, if they gave one
     */
    public void recordLogin(String email, String username, String firstName) {
        this.lastLoginAt = Instant.now();
        if (hasText(email)) {
            this.email = email;
        }
        if (hasText(username)) {
            this.displayName = username;
        }
        if (hasText(firstName)) {
            this.firstName = firstName;
        }
    }

    /** What to call them when talking to them: their first name if they gave one, else their displayName; null if neither. */
    public String nameToGreet() {
        if (hasText(firstName)) {
            return firstName;
        }
        return hasText(displayName) ? displayName : null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * displayName is the user's Clerk username, copied on each login (see
     * recordLogin); it stays null until a token brings one — a real signal
     * (UserResponse.from surfaces it as-is), not a bug. Everywhere a name gets
     * shown to someone other than the user themself (note authorship,
     * batched author-name lookups), read this
     * instead of the raw field: falling back to the email's local part
     * keeps those call sites from ever handling a null, notably
     * Collectors.toMap(User::getId, ...), which throws on any null value.
     */
    public String getResolvedDisplayName() {
        if (displayName != null && !displayName.isBlank()) {
            return displayName;
        }
        if (email != null && email.contains("@")) {
            return email.substring(0, email.indexOf('@'));
        }
        return "Someone";
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
