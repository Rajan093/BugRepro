package io.example.library;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FineCalculatorTest {

    @Test
    void lateReturnIsFinedPerDay() {
        Book book = new Book("b1", "Dune", "Frank Herbert");
        Member member = new Member("m1", "Asha", "asha@example.com");
        LocalDate due = LocalDate.of(2026, 3, 16);
        Loan loan = new Loan("L1", book, member, due.minusDays(14), due);
        loan.markReturned(due.plusDays(3));
        assertEquals(75, new FineCalculator(25).fineFor(loan, due.plusDays(10)));
    }
}
