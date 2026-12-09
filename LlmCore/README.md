# WebPlugins LlmCore (`llm-core`)

Zero-dependency pure **Java 21** CPU Transformer inference/training engine, biological two-origin memory (`MemoryBank`), and holdout-verified continual consolidation library powering [`Llm`](../Llm/README.md).
外部ライブラリ・ネイティブ依存・JavaFX に一切依存しない純粋 **Java 21** 製の CPU Transformer 学習・推論、二起源記憶（`MemoryBank`）、およびホールドアウト検証付き継続学習エンジンです（[`Llm`](../Llm/README.md) プラグインに内蔵）。

---

## Table of Contents / 目次

- [Overview / 概要](#overview--概要)
- [Module, Artifact & Threading / モジュール・ビルド構成・スレッド設定](#module-artifact--threading--モジュールビルド構成スレッド設定)
- [Complete Java API Reference (16 Public Types) / Java API リファレンス](#complete-java-api-reference-16-public-types--java-api-リファレンス)
- [Java Usage Example / Java 使用例](#java-usage-example--java-使用例)
- [Internationalization, Requirements & Licenses / 多言語・要件・ライセンス](#internationalization-requirements--licenses--多言語要件ライセンス)

---

## Overview / 概要

* **LlmCore** (`ken.mizoguch:llm-core:2026.10.11`) is a plain unshaded library (`LlmCore/target/llm-core-2026.10.11.jar`) shaded into `Llm.jar`.
* **Architecture Highlights / アーキテクチャ概要**:
  1. **Transformer & Clean `LMC2` Checkpoints (`ModelStore`)**: Pure Java 21 multi-threaded CPU matrix math (`Tensor`), Pre-LayerNorm (`Tensor.layerNorm`) + causal multi-head self-attention + GELU FFN (`TransformerModel`, `KvCache`), `AdamW` optimizer, `ByteTokenizer` / `CharTokenizer`, and top-k / top-p / min-p / repetition-penalty `Sampler`. Persists `LMC2` checkpoints (`CRC32`-verified, keeping cognitive memory decoupled) and loads legacy `LMC1`–`LMC4` formats.
  2. **Biological Two-Origin Memory (`MemoryBank`)**:
     * **`Origin.INSTINCT` (`Layer.INSTINCT`)**: Immutable innate rules, procedures, facts, and anchor corpus (`addInstinct`, `seedInstinctCorpus`, `exportInstinctPack`, `inheritInstinctPack`). Never decays or expires, cannot be forgotten via cognition resets, and serves as replay/holdout anchors.
     * **`Origin.COGNITION`**: Acquired memory across `Layer.WORKING` (short-TTL buffer), `Layer.EPISODIC` (half-life exponential decay), and `Layer.SEMANTIC` (confirmed knowledge supporting revision via `supersededById`, `AVOIDANCE`/`CORRECTION`, and weight consolidation). Retrieved via BM25/IDF over Latin + CJK bigrams weighted by authority (`INSTINCT > SEMANTIC > EPISODIC > WORKING`), plus prefix assist and forbidden-pattern suppression (`applyLocalAssist`).
  3. **Holdout-Verified Consolidation (`LlmCore.consolidate()`)**: Mixes unconsolidated `SEMANTIC` entries with `INSTINCT` & prior replay, applies response-masked unlikelihood for `AVOIDANCE`, validates against Instinct + Cognitive holdouts (with half-LR retry and rollback), and supports cooperative preemption (`requestLearningPreemption()`).

---

## Module, Artifact & Threading / モジュール・ビルド構成・スレッド設定

* **Artifact**: `ken.mizoguch:llm-core:2026.10.11` (zero compile dependencies; JUnit 5 `5.14.4` for tests).
* **Java Module**: `ken.mizoguch.webviewer.llm.core` (`exports ken.mizoguch.webviewer.llm.core;`).
* **CPU Threading Property (`Tensor`)**: `-Dwebviewer.llm.threads=<N>`:
  * `N <= 1`: forces deterministic single-threaded execution.
  * Unset / default: uses `ForkJoinPool.commonPool().getParallelism() + 1` threads automatically when tensor work exceeds `PART_VALUES = 131072` (`1 << 17`) elements.

---

## Complete Java API Reference (16 Public Types) / Java API リファレンス

Package: `ken.mizoguch.webviewer.llm.core` *(plus package-private `LlmCoreI18n` helper)*.

### 1. `LlmCore` (`public final class LlmCore`)
* **Constants**: `MAX_EPOCHS = 100000`, `MAX_TOKENS = 4096`; states `IDLE = 0`, `TRAINING = 1`, `ANSWERING = 2`, `EVALUATING = 3`, `CONTINUAL_TRAINING = 4`.
* **Nested Types**: `TrainResult` (`loss`, `steps`, `epochs`, `seconds`, `stopped`), `EvalResult` (`loss`, `perplexity`, `tokens`, `windows`, `seconds`, `stopped`), `TrainOptions(epochs, learningRate, minLearningRate, warmupSteps, gradientAccumulation)`, `AnswerResult` (`text`, `tokens`, `seconds`, `stopped`, `ended`, `meanLogProb`, `confidence`, `meanMargin`, `memoryHits`, `suppressedForbidden`).
* **Methods**: `LlmCore()`, `state()`, `isIdle()`, `continual()`, `consolidate()`, `recallMemory(query, scopes, maxLayer, limit, includeAvoidances)`, `requestLearningPreemption()`, `releaseLearningPreemption()`, `isLearningPreempted()`, `stop()`, `newModel(ModelConfig)`, `load(Path)`, `save(Path)`, `unload()` (`newModel`/`load`/`unload` preserve `MemoryBank`), `hasModel()`, `path()`, `config()`, `tokenizer()`, `parameters()`, `steps()`, `loss()`, `texts()`, `tokens()`, `tokenize(String)`, `detokenize(int[])`, `setLearningRate`/`learningRate` (`(0, 0.1]`), `setWeightDecay`/`weightDecay` (`[0, 0.5]`), `setLargestGradient`/`largestGradient` (`>= 0`), `evaluate(List<String>)`, `train(List<String>, int, Double, LlmCoreListener)`, `train(List<String>, TrainOptions, LlmCoreListener)`, `generate(String, int, Sampler, LlmCoreListener)`.

### 2. `ModelConfig` (`public final class ModelConfig`)
* **Constants**: `VOCAB_BYTE = 0` (`"byte"`), `VOCAB_CHAR = 1` (`"char"`), `MAX_PARAMETERS = 24000000L`, `MIN_D_MODEL = 16`..`512`, `MIN_LAYERS = 1`..`16`, `MIN_HEADS = 1`..`16`, `MIN_CONTEXT = 16`..`512`, `MIN_VOCAB = 8`..`20000`.
* **Defaults**: `vocabType=VOCAB_BYTE`, `vocabSize=257`, `dModel=128`, `heads=4`, `layers=4`, `context=256`, `seed=20261017L`.
* **Methods**: Constructors `ModelConfig()`, `ModelConfig(ModelConfig)`, getters/setters (`vocabType`, `vocabSize`, `dModel`, `heads` where `dModel % heads == 0`, `layers`, `context`, `seed`), `vocabName()`, `vocabTypeOf(String)`, `parameters()`, `isValid()`, `isTrainable()`, `equals`/`hashCode`/`toString`.

### 3. `Sampler` (`public final class Sampler`)
* **Constants**: `GREEDY = 0d`, `NO_TOP = 0`, `NO_TAIL = 1d`, `NO_MIN_PROBABILITY = 0d`, `NO_REPETITION_PENALTY = 1d`.
* **Constructors**: `Sampler()` (`temperature=0`, `topCount=0`, `topSum=0.9`, `minProbability=0`, `repetitionPenalty=1`), `Sampler(temp, topCount, topSum, random)`, `Sampler(temp, topCount, topSum, minProbability, repetitionPenalty, random)`.
* **Methods**: `setTemperature`/`temperature`, `setTopCount`/`topCount`, `setTopSum`/`topSum`, `setMinProbability`/`minProbability`, `setRepetitionPenalty`/`repetitionPenalty`, `pick(float[])`, `pick(float[], int[], int)`, `static largest(float[])`.

### 4–6. `Tokenizer`, `ByteTokenizer`, `CharTokenizer`
* **`Tokenizer`**: `end()`, `size()`, `encode(String)`, `decode(int[])`, `writeVocab(DataOutputStream)`, `readVocab(DataInputStream, int)`.
* **`ByteTokenizer`**: `SIZE = 257`, `END = 256`, `ByteTokenizer()`.
* **`CharTokenizer`**: `END = 0`, `UNKNOWN = 1`, `FIRST = 2`, `CharTokenizer()`, `CharTokenizer(List<Integer>)`, `setCharacters`, `characters`, `learn(String)`, `identifier(int)`.

### 7–11. Core Engine Classes
* **`TransformerModel`** (nested `KvCache` with `reset()`, `length()`): `TransformerModel(ModelConfig)`, `weights()`, `gradients()`, `config()`, `vocabulary()`, `width()`, `context()`, `newCache()`, `prefill`, `step`, `logits`, `loss`, `next`.
* **`AdamW`**: `AdamW(float[][])`, `AdamW(float[][], boolean[])`; defaults `learningRate=0.003`, `weightDecay=0.01`, `largestGradient=1.0`; `steps()`, `reset()`, `step(...)` overloads.
* **`Tensor`**: static ops `ab`, `atb`, `abt`, `mv`, `addBias`, `add`, `columnSum`, `zero`, `zeroSlice`, `copy`, `gelu`, `geluValue`, `geluDerivative`, `gather`, `scatter`, `softmax`, `layerNorm`, `layerNormBackward`, `norm`.
* **`Dataset`**: `Dataset(Tokenizer)`, `tokenizer()`, `add`, `addAll`, `clear`, `count()`, `tokens()`, `isEmpty()`, `isShort()`, `windows(int, int)`, `sample(Random, int)`, `tokens(int)`.
* **`ModelStore`**: `record Metadata(steps, loss, learningRate, weightDecay, largestGradient)` (`Metadata.EMPTY`), `Content` (`isLoaded`, `error`, `config`, `tokenizer`, `weights`, `metadata`, `formatVersion`), `save(...)`, `load(Path)`, `values(float[][])`.

### 12. `MemoryBank` (`public final class MemoryBank`)
* **Enums**: `Origin { INSTINCT, COGNITION }`, `Layer { INSTINCT, WORKING, EPISODIC, SEMANTIC }`, `Kind { FACT, RULE, PROCEDURE, CORRECTION, AVOIDANCE, EXPERIENCE }`.
* **Records**: `Entry`, `SearchHit`, `InstinctPack`, `Snapshot`, `LocalAssist`, `ConsolidationTarget`, `ConsolidationBatch`, `CurateSummary`.
* **Methods**: `setClock`/`clock`/`nowMillis`, `addInstinct`, `recordWorking`, `recordEpisodic`, `confirmSemantic`, `promote`, `setPinned`, `forget`, `curate`, `recall`, `applyLocalAssist`, `seedInstinctCorpus`/`instinctCorpus`, `prepareConsolidationBatch`/`markConsolidated`/`pendingConsolidationCount`, `list`, `get`, `count`, `hasUnconsolidatedSemantic`, `exportInstinctPack`/`inheritInstinctPack`, `clearCognition`/`clearAll`, `snapshot`/`restore`.

### 13. `ContinualConfig` (`public final class ContinualConfig`, with `Builder`)
Construct via `ContinualConfig.defaults()`, `ContinualConfig.builder()...build()`, or `toBuilder()`.

| Parameter | Type | Default | Range | Description / 説明 |
| :--- | :--- | :--- | :--- | :--- |
| `maxWorkingEntries` / `workingTtlMinutes` | `int` / `long` | `128` / `30` | `4..10000` / `1..10080` | Working-layer capacity & TTL / 作業記憶上限・TTL（分） |
| `maxEpisodicEntries` / `episodicHalfLifeHours` | `int` / `double` | `1024` / `72.0` | `16..20000` / `0.01..87600` | Episodic capacity & half-life decay / エピソード記憶上限・半減期 |
| `maxSemanticEntries` / `confirmEvidenceThreshold` | `int` / `int` | `2048` / `2` | `16..50000` / `1..100` | Semantic capacity & promotion threshold / 意味記憶上限・昇格閾値 |
| `episodicPromoteStrength` / `episodicForgetThreshold` | `double` | `0.70` / `0.08` | `0..1` / `0..0.95` | Promotion & decay-forget thresholds / 昇格強度・忘却閾値 |
| `localRecallEnabled` / `localRecallBoost` | `boolean` / `double` | `true` / `4.0` | `true/false` / `0..20` | Prefix recall assist & logit boost / 推論時記憶補助 |
| `consolidationBatchSize` / `Epochs` / `LearningRate` | `int`/`int`/`double` | `16` / `2` / `0.0005` | `1..256` / `1..20` / `1e-7..0.05` | Batch size, epochs & consolidation LR / 統合バッチ設定 |
| `instinctReplayRatio` / `holdoutSize` | `double` / `int` | `1.0` / `32` | `0..10` / `1..512` | Anchor replay ratio & holdout count / リプレイ比・評価件数 |
| `maxInstinctRegression` / `maxCognitiveRegression` | `double` | `0.03` / `0.05` | `0..1` | Allowed holdout loss regressions / 許容悪化閾値 |
| `allowVocabularyGrowth` | `boolean` | `true` | `true/false` | Allow `CharTokenizer` growth during consolidation / 語彙拡張許可 |

### 14–16. `ContinualLearner`, `LlmCoreListener`, `LlmCoreException`
* **`ContinualLearner`**: `StepOutcome { CONSOLIDATED, NO_PENDING, ROLLED_BACK, PREEMPTED, SKIPPED }`, `StepResult`, `Stats`, `ContinualLearner()`, `ContinualLearner(ContinualConfig)`, `memory()`, `config()`, `setConfig()`, `addInstinct`, `recordWorking`, `recordEpisodic`, `confirmSemantic`, `promote`, `forget`, `curate`, `recall`, `seedInstinctCorpus`, `hasPendingConsolidation`, `stats`, `resetCounters`, `static isDegenerate(String)`.
* **`LlmCoreListener`**: `default onProgress(epoch, epochs, steps, loss, seconds)`, `default onToken(piece)`, `default onLog(message)`.
* **`LlmCoreException`**: `RuntimeException` for validation/state failures.

---

## Java Usage Example / Java 使用例

```java
ModelConfig cfg = new ModelConfig();
LlmCore llm = new LlmCore();
llm.newModel(cfg);

LlmCore.TrainOptions opts = new LlmCore.TrainOptions(10, 0.003, 0.0005, 5, 1);
llm.train(List.of("User: Safe torque limit?\nAssistant: 12 Nm max.\n"), opts, new LlmCoreListener() {});

llm.continual().addInstinct(MemoryBank.Kind.RULE, "plc", "torque limit", "Never exceed 12 Nm.", 1.0, "spec");
llm.continual().confirmSemantic(MemoryBank.Kind.FACT, "plc", "clamp pressure", "4.5 bar", null, 0.9, "operator", false);
ContinualLearner.StepResult step = llm.consolidate();

Sampler sampler = new Sampler(0.2, 40, 0.9, 0.0, 1.1, new java.util.Random(42));
LlmCore.AnswerResult ans = llm.generate("User: clamp pressure?\nAssistant: ", 64, sampler, null);
llm.save(Path.of("model.lmc"));
```

---

## Internationalization, Requirements & Licenses / 多言語・要件・ライセンス

* **I18n (`en` / `ja`)**: Exceptions, training/consolidation logs, `ModelStore` errors, and `ContinualLearner` status messages localize automatically via `-Ddecotofu.language` / `Locale.Category.DISPLAY` using `java.base` only (no external deps).
* **Requirements & Build**: JDK 21+, Maven 3.8+, zero runtime dependencies (`mvn -B -pl LlmCore test` / `mvn -B -pl LlmCore package` → `LlmCore/target/llm-core-2026.10.11.jar`).
* **Licenses**: Contains no third-party libraries; author copyright reserved (`mizoguch-ken`).
