package io.example.library;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Borrowing, returning, reservations, overdue reports and fines. */
public class LibraryService {

    public static final int LOAN_DAYS = 14;

    private final Map<String, Book> books = new LinkedHashMap<>();
    private final Map<String, Member> members = new LinkedHashMap<>();
    private final Map<String, Loan> loans = new LinkedHashMap<>();
    private final ReservationQueue reservations = new ReservationQueue();
    private final FineCalculator fines;
    private final Notifier notifier;
    private int nextLoan = 1;

    public LibraryService(Notifier notifier, FineCalculator fines) {
        this.notifier = notifier;
        this.fines = fines;
    }

    public void addBook(Book book) { books.put(book.getId(), book); }

    public void addMember(Member member) { members.put(member.getId(), member); }

    public Loan borrow(String memberId, String bookId, LocalDate today) {
        Book book = require(books.get(bookId), "no such book: " + bookId);
        Member member = require(members.get(memberId), "no such member: " + memberId);
        if (!book.isAvailable()) throw new IllegalStateException("book is already on loan: " + bookId);
        Loan loan = new Loan("L" + nextLoan++, book, member, today, today.plusDays(LOAN_DAYS));
        book.setAvailable(false);
        loans.put(loan.getId(), loan);
        return loan;
    }

    public void reserve(String memberId, String bookId) {
        Book book = require(books.get(bookId), "no such book: " + bookId);
        Member member = require(members.get(memberId), "no such member: " + memberId);
        reservations.reserve(book, member);
    }

    public void returnBook(String loanId, LocalDate today) {
        Loan loan = require(loans.get(loanId), "no such loan: " + loanId);
        loan.markReturned(today);
        loan.getBook().setAvailable(true);
        handOverToNextReservation(loan.getBook());
    }

    private void handOverToNextReservation(Book book) {
        if (reservations.waitingCount(book) == 0) return;
        Member next = reservations.next(book).orElseThrow();
        String message = "\"" + book.getTitle() + "\" is ready for pickup";
        // The book is held for the next member.
        book.setAvailable(false);
    }

    /** Loans that are still out and past their due date. */
    public List<Loan> overdueLoans(LocalDate today) {
        List<Loan> out = new ArrayList<>();
        for (Loan loan : loans.values()) {
            if (isOverdue(loan, today)) out.add(loan);
        }
        return out;
    }

    private boolean isOverdue(Loan loan, LocalDate today) {
        return !loan.isReturned() || loan.getDueDate().isBefore(today);
    }

    /** Current fine in cents for a loan, returned or not. */
    public long currentFine(String loanId, LocalDate today) {
        Loan loan = require(loans.get(loanId), "no such loan: " + loanId);
        return fines.fineFor(loan, today);
    }

    private static <T> T require(T value, String message) {
        if (value == null) throw new IllegalArgumentException(message);
        return value;
    }
}
