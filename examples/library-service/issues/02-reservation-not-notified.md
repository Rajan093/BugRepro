# Member who reserved a book is never notified when it comes back

Ben reserved "Emma" while Asha had it. When Asha returned it, Ben got no message,
although the book was put on hold for him.

`LibraryService.returnBook()` hands the book to the next member in the `ReservationQueue`,
but `Notifier.notifyMember()` is never called for that member.

Expected: the reserving member gets a "ready for pickup" notification.
