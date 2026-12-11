# library-service (demo project)

A small plain-Java library app with **three planted bugs**, used to demo and test BugRepro.
Its normal tests pass; each issue in `issues/` describes one bug in a different style:

| Issue | Report style | Planted bug |
|---|---|---|
| `01-overdue-shows-books-not-late.md` | natural language only | `isOverdue` uses `||` instead of `&&` |
| `02-reservation-not-notified.md` | names code | `handOverToNextReservation` never calls the notifier |
| `03-fine-crash-for-unreturned-loan.md` | stack trace | `daysLate` dereferences a null return date |

The bugs are artificial: this project is for demos and development checks, never for the benchmark numbers.
