# Checking the fine for a book that is still out crashes

Asking for the current fine of a loan that hasn't been returned yet throws an exception
(the fine should be counted up to today).

```
java.lang.NullPointerException: Cannot invoke "java.time.LocalDate.isAfter(java.time.chrono.ChronoLocalDate)" because the return value of "io.example.library.Loan.getReturnedOn()" is null
	at io.example.library.FineCalculator.daysLate(FineCalculator.java:22)
	at io.example.library.FineCalculator.fineFor(FineCalculator.java:17)
	at io.example.library.LibraryService.currentFine(LibraryService.java:78)
	at io.example.library.web.LoanController.fine(LoanController.java:41)
```
