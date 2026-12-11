package io.example.library;

import java.time.LocalDate;

/** One borrowing of a book by a member. */
public class Loan {
    private final String id;
    private final Book book;
    private final Member member;
    private final LocalDate borrowedOn;
    private final LocalDate dueDate;
    private LocalDate returnedOn;

    public Loan(String id, Book book, Member member, LocalDate borrowedOn, LocalDate dueDate) {
        this.id = id;
        this.book = book;
        this.member = member;
        this.borrowedOn = borrowedOn;
        this.dueDate = dueDate;
    }

    public String getId() { return id; }
    public Book getBook() { return book; }
    public Member getMember() { return member; }
    public LocalDate getBorrowedOn() { return borrowedOn; }
    public LocalDate getDueDate() { return dueDate; }
    public LocalDate getReturnedOn() { return returnedOn; }
    public boolean isReturned() { return returnedOn != null; }
    void markReturned(LocalDate date) { this.returnedOn = date; }
}
