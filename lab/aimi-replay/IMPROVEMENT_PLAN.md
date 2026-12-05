# Improvement audit plan — 2026-12-05

Synthetic data only. Keep the frozen bench build and production dosing rules unchanged. Virtual pump testing is not physical pump validation or clinical approval. Follow RULES_FOR_CHATGPT.md and retain all safety gates.

- [ ] 1. Step 18 reproducibility: compare all 18 scenario token sets; paired same-source report-only off/on runs; reconcile all metrics and explain any differences. Same-source control PASS: run 47482685877, 36/36 successful, 108/108 rounded metrics identical, CTRL13A PASS. Historical 3-cell difference remains open; not caused by toggling report-only modules.
- [ ] 2. Synthetic model validation: IN PROGRESS. Prior shape error 0.1869 to 0.1587; held-out seeds 4–6 paired baseline/calibrated shape audit submitted in 2f3c5fd1. This is internal generalization only, not clinical validation.
- [ ] 3. Rebound Guard: review evidence and existing safety failures, verify default-off and no insulin addition; do not change dosing rules without separate review.
- [ ] 4. SMARTS and Split Bolus: audit existing paired evidence, test coverage, cancellation and duplicate delivery safeguards; no new dosing implementation.
- [ ] 5. AutoISF weight cards: assess attribution accuracy and false positives on synthetic planted cases; report-only.
- [ ] 6. Basal, CR and ISF learner: assess existing evidence and false positives; report-only.
- [ ] 7. Safety audit: limits, stale inputs, restarts, duplicate delivery, fail-closed behavior.
- [ ] 8. Apex v4 driver: static review and existing virtual tests; physical hardware validation remains separate.
- [ ] 9. SMS and iPhone integration: virtual tests and review of authorization and duplicate handling.
- [ ] 10. Final CI, virtual bench and test-only APK provenance; report limitations and unresolved blockers. No patient installation or clinical clearance implied.

Mark a task complete only with evidence, commit/run references and results. Do not equate execution success with safety acceptance.
