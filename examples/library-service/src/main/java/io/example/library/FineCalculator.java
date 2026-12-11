package io.example.library;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** Late fees: a fixed amount per day after the due date. */
public class FineCalculator {

    private final long centsPerDay;

    public FineCalculator(long centsPerDay) {
        this.centsPerDay = centsPerDay;
    }

    /** Fine in cents for a loan as of the given day (returned or still out). */
    public long fineFor(Loan loan, LocalDate today) {
        long days = daysLate(loan, today);
        return days <= 0 ? 0 : days * centsPerDay;
    }

    private long daysLate(Loan loan, LocalDate today) {
        LocalDate end = loan.getReturnedOn().isAfter(today) ? today : loan.getReturnedOn();
        return ChronoUnit.DAYS.between(loan.getDueDate(), end);
    }
}
