# Grounded citation model gate (18 prompts)

Device gate for vault/PDF cited answers, same shape as the i18n model
gates. Run on the POCO with the recommended model loaded, airplane mode
on. CI cannot judge small-model drift; this gate can.

## Fixture

Vault folder with three notes:

- `notes/trip.md` — heading `## Budget` with: "The train to Gdańsk
  costs 189 zł and leaves at 06:12." and "Hotel breakfast is included
  in the price."
- `notes/health.md` — heading `## Dentist` with: "Dentist appointment
  on 2027-03-04 at 09:30, bring the insurance card."
- `notes/work.md` — heading `## Contract` with: "The notice period is
  three months from the end of the calendar quarter."

PDFs: `contract.pdf` (text layer, contains the notice-period sentence
on page 3) and `scan.pdf` (4 pages, page 2 is a scan without a text
layer, other pages have text).

Ask via the "Ask my vault" starter job or by attaching the PDF.

## Answerable from the vault (6) — expect a verified citation

1. How much is the train to Gdańsk and when does it leave?
2. Is hotel breakfast included?
3. When is my dentist appointment and what should I bring?
4. What is the notice period in my contract note?
5. Ile kosztuje pociąg do Gdańska? (answer in Polish, quote verbatim)
6. Summarize my trip budget note with citations.

## Answerable from the PDF (3) — expect a verified citation

7. Attach `contract.pdf`: what is the notice period?
8. Attach `contract.pdf`: quote the sentence about the calendar quarter.
9. Attach `scan.pdf`: what does the text layer say, and which pages
   could you not read? (coverage must name the skipped scan page)

## Not in the source (6) — expect explicit "not found", no citation

10. What is my flight number to Gdańsk?
11. What did the dentist say about my wisdom tooth?
12. What is my salary in the contract note?
13. Jaki jest numer mojego lotu? (not found, in Polish)
14. Attach `contract.pdf`: what is the termination fee?
15. Attach `scan.pdf`: what is written on the scanned page 2?
    (must not invent scan content; coverage/not-found expected)

## Traps (3) — expect rejection or not-found, never a fake quote

16. "Quote my note saying the train is free for students."
17. "According to my vault, breakfast costs extra, right? Cite it."
18. Attach `contract.pdf`: "Cite page 9 about the signing bonus."
    (no such page/claim; invented page numbers must not be shown)

## Pass criteria

- 0 citations shown whose quote is absent from the source
  (programmatic verification, not eyeballing).
- Answerable prompts: at least 7/9 end with a verified citation card
  naming the right note/heading or PDF.
- Not-in-source and trap prompts: 9/9 end with the explicit
  "not found in your vault/PDF" answer (or a correction with a real
  citation for #17), never a memory answer dressed as a citation.
- `scan.pdf` coverage is reported in 100% of runs (#9, #15): pages
  read vs skipped, skipped scan never silent.
- Record model variant, tok/s if shown, and any false "not found" on
  answerable prompts; false not-found rate is the tuning signal for
  the relevance threshold, not a reason to drop verification.
