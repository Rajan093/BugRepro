package io.example.library;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Members waiting for a book, first come first served. */
public class ReservationQueue {
    private final Map<String, Deque<Member>> waiting = new HashMap<>();

    public void reserve(Book book, Member member) {
        waiting.computeIfAbsent(book.getId(), k -> new ArrayDeque<>()).addLast(member);
    }

    public Optional<Member> next(Book book) {
        Deque<Member> q = waiting.get(book.getId());
        return q == null ? Optional.empty() : Optional.ofNullable(q.pollFirst());
    }

    public int waitingCount(Book book) {
        Deque<Member> q = waiting.get(book.getId());
        return q == null ? 0 : q.size();
    }
}
