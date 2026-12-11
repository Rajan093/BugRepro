package io.example.library;

/** Sends messages to members (email in production). */
public interface Notifier {
    void notifyMember(Member member, String message);
}
