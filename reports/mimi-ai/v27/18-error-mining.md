# 18 — Error Mining & Confusion Analysis

From `15-confusion-matrix.json` and `07-intent-evaluation.json`:
- **Test Accuracy**: **92.68%** across 16 intent classes.
- **Hidden Holdout Accuracy (Zero Template Overlap)**: **76.14%** — intentionally strict split where holdout phrasing templates never appeared in training.
- **Negation Accuracy**: **100.00%**.

## Top Observed Confusions & Remediation Roadmap
1. **Unseen-template colloquial paraphrases (`hidden_holdout` 76.14% vs `test` 92.68%)**:
   - *Cause*: Bag-of-n-grams TF-IDF cannot capture deep semantic similarity when novel vocabulary appears with zero lexical overlap.
   - *Remediation*: Fine-tune a Vietnamese neural bi-encoder (`SentenceTransformer` / `PhoBERT` / `bge-m3`) on `mimi_v27_50k.jsonl` once a CUDA GPU environment (Python 3.11/3.12 + PyTorch) is available.
2. **Short ambiguous utterances (`AMBIGUOUS_OUT_OF_SCOPE` vs `ASK_INFO`)**:
   - *Cause*: Single-word or 2-word fragments without step context.
   - *Remediation*: Always pass `currentStep` + `activeSlot` into Tier-1/Tier-3 context resolution (already verified 55/55 in Playwright held-out live DOM tests).
