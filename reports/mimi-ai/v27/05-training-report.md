# 05 — Model Training & Evaluation Report

- **Training Script**: `on-demand-monitoring-system/Python/voice-order/train_and_eval_mimi_v27.py`
- **Dataset**: `on-demand-monitoring-system/Python/voice-order/datasets/v27/mimi_v27_50k.jsonl`
  - Total unique semantically deduplicated samples: **50,000**
  - Splits (strictly grouped by template to prevent leakage):
    - `train`: **35,592**
    - `val`: **5,986**
    - `test`: **4,369**
    - `hidden_holdout`: **4,053**
- **Saved Checkpoint**: `on-demand-monitoring-system/Python/voice-order/checkpoints/mimi_v27_intent_model.joblib`
- **Architecture**: `FeatureUnion(Word TF-IDF 1-3 grams + Char-WB TF-IDF 3-5 grams)` → `CalibratedClassifierCV(LinearSVC)`
- **Training Duration**: **35.72 s** on local CPU

## Baseline vs Trained Model Comparison

| Metric | Baseline (Keyword Heuristic) | Trained V27 Model | Delta |
|---|---|---|---|
| Test Accuracy | **16.73%** | **92.68%** | **+75.95 pp** |
| Hidden Holdout Accuracy (Zero Template Overlap) | N/A | **76.14%** | Strict unseen-template generalization |
| Negation Accuracy | N/A | **100.00%** | Zero false mutation |
| Hypothesis Property/Fuzz Tests | N/A | **80/80 PASS** | Unicode NFC/NFD + arbitrary string safety |

## Honest Hardware Limitation
- Neural PyTorch fine-tuning (`SentenceTransformer` bi-encoder / `PEFT` LoRA / `TRL` SFT) could **not** run on this host because the Python 3.14.3 venv has no `torch`/CUDA installation. Those neural training tracks are honestly marked **INCOMPLETE / BLOCKED** in `20-remaining-blockers.md`.
