# Improvement audit plan — 2026-12-05

Synthetic data only. Keep the frozen bench build and production dosing rules unchanged. Virtual pump testing is not physical pump validation or clinical approval. Follow RULES_FOR_CHATGPT.md and retain all safety gates.

- [ ] 1. Step 18 reproducibility: compare all 18 scenario token sets; paired same-source report-only off/on runs; reconcile all metrics and explain any differences. Same-source control PASS: run 47482685877, 36/36 successful, 108/108 rounded metrics identical, CTRL13A PASS. Historical 3-cell difference remains open; not caused by toggling report-only modules.
- [ ] 2. Synthetic model validation: held-out shape audit completed, run 47495845571, 7/7 jobs successful, CTRL13A PASS. Combined shape MAE 0.18275 -> 0.15868 (13.17% lower), all three held-out seeds improve shape fit. However all three show higher TBR, TAR and CV in the calibrated synthetic scenario. Internal shape generalization confirmed only; independent clinical accuracy and broader stress validation remain unproven. Do not interpret as improved algorithm or approve deployment.
- [ ] 3. Rebound Guard: previous safety screen failed (best 8/9); keep disabled. Retrospective synthetic-only RGSHADOW diagnostic source a2b53c97 adds repeat-low detection and unit tests, with no pump commands or treatment recommendations. Four paired audit off/on jobs requested in 672ebb8e, one CTRL13A. Compile and execution unverified at submission; require identical six rounded metrics and event review. Insulin activity, deviations and exact guard release reasons are not available in existing replay rows. This is diagnostic instrumentation, not a new guard or clinical acceptance.
- [ ] 4. SMARTS and Split Bolus: audit existing paired evidence, test coverage, cancellation and duplicate delivery safeguards; no new dosing implementation.
- [ ] 5. AutoISF weight cards: assess attribution accuracy and false positives on synthetic planted cases; report-only.
- [ ] 6. Basal, CR and ISF learner: assess existing evidence and false positives; report-only.
- [ ] 7. Safety audit: limits, stale inputs, restarts, duplicate delivery, fail-closed behavior.
- [ ] 8. Apex v4 driver: static review and existing virtual tests; physical hardware validation remains separate.
- [ ] 9. SMS and iPhone integration: virtual tests and review of authorization and duplicate handling.
- [ ] 10. Final CI, virtual bench and test-only APK provenance; report limitations and unresolved blockers. No patient installation or clinical clearance implied.

Mark a task complete only with evidence, commit/run references and results. Do not equate execution success with safety acceptance.
