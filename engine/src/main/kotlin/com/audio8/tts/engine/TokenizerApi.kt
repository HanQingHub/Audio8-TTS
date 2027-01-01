package com.audio8.tts.engine

import java.nio.file.Path

/** Byte-level BPE tokenizer matching the official tokenizer.json for either model. */
interface Audio8Tokenizer {
    fun encode(text: String): IntArray
}

interface PromptEncoder {
    /** Returns [11][sequence] packed token codes: row 0 = text/audio tokens, rows 1..10 = reference codebooks. */
    fun build(targetText: String, referenceText: String, referenceCodes: Array<IntArray>): Array<IntArray>
    /** Number of leading prompt columns independent of the target text (reference voice prefix). */
    fun sharedPrefixLength(referenceText: String, referenceCodes: Array<IntArray>): Int
}

object Audio8Text {
    fun loadTokenizer(tokenizerJson: Path, cacheDir: Path? = null): Audio8Tokenizer = BpeTokenizer.fromFile(tokenizerJson, cacheDir)
    fun promptEncoder(tokenizer: Audio8Tokenizer, semanticBeginId: Int, numCodebooks: Int = 10): PromptEncoder = Audio8PromptEncoder(tokenizer, semanticBeginId, numCodebooks)
}
