/*
 * Copyright 2026 bidet-ai contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.ai.edge.gallery.bidet.cleaning

/**
 * v28 (2026-05-15): strips MODEL meta-preamble from a single cleaned chunk's output
 * BEFORE it is stitched into the user-visible final text.
 *
 * The bug this fixes (confirmed verbatim on-device in a real 6-part run)
 * ------------------------------------------------------------------------
 * The chunked-clean long-dump path in
 * [com.google.ai.edge.gallery.bidet.service.CleanGenerationService] appends a per-chunk
 * instruction to the system prompt:
 *
 *   "(You are cleaning part 5 of 6 of a long brain dump. Stay faithful to THIS
 *    segment only — do not re-introduce content from earlier parts and do not
 *    preface your output with meta-commentary about parts.)"
 *
 * Gemma 4 E2B int4 on Tensor G3 is a small quantized model and frequently ECHOES
 * that instruction back at the top of its output anyway — the exact thing the
 * instruction asks it not to do. When `parts.add(partText.trim())` keeps that
 * echoed preamble, the final `parts.joinToString("\n\n")` the user copies/shares
 * contains the leaked stitching instruction verbatim. We can't make the model
 * obey an instruction, so we strip the echo deterministically after the fact.
 *
 * Design (mirrors [TranscriptSanitizer]): pure logic, no Android deps, idempotent,
 * conservative — only kill text that is unambiguously meta-preamble. Never rewrite
 * or drop real cleaned content. A false negative (a stray "Part 2:" survives) is a
 * cosmetic blemish; a false positive (eating the user's actual first sentence)
 * destroys data, so every pattern is anchored to the start of the output and the
 * shapes the model actually emits.
 */
object ChunkOutputSanitizer {

    /**
     * Strip leading model meta-preamble from one chunk's raw output.
     *
     * Removes, from the START of the text only (looping so a stacked
     * "Part 2 of 6:\nHere is the cleaned text:" is fully peeled):
     *
     *  - An echoed parenthetical stitching instruction:
     *    "(You are cleaning part N of M of a long brain dump. Stay faithful…)".
     *    Matched with or without the surrounding parens and tolerant of the
     *    model re-wording it slightly, anchored on the "cleaning part N of M"
     *    + "long brain dump" / "Stay faithful" / "meta-commentary" signature.
     *  - A bare "Part N of M:" / "Part N:" / "Part N of M —" header line.
     *  - Generic answer-preamble lines the model loves to lead with:
     *    "Here is the cleaned text:", "Here's the cleaned-up version:",
     *    "Cleaned text:", "Sure, here is…:", "Okay, here's…:".
     *  - "Stay faithful to this segment only…" sentence if it leaks on its own
     *    (model split the instruction off the parenthetical).
     *
     * Anything that is NOT one of these stays untouched.
     */
    fun stripMetaPreamble(text: String): String {
        if (text.isBlank()) return ""
        var out = text.trim()

        // 0) INLINE meta-line removal — runs FIRST and everywhere, not just at
        //    the start. Gemma 4 E2B doesn't only echo the stitch instruction as
        //    a leading preamble: in real 6-chunk runs it formats the instruction
        //    as MID-DOCUMENT markdown content, e.g.
        //
        //        **Brain Dump Process**
        //        *   Cleaning part 5 of 6 of a long brain dump.
        //        *   Stay faithful to this segment only — do not re-introduce
        //            content from earlier parts and do not preface your output
        //            with meta-commentary about parts.
        //
        //    The leading-preamble peel below can't reach that. removeMetaLines
        //    drops ANY whole line (incl. "*"/"-" bullets, numbered list items)
        //    whose text carries a [META_SIGNATURE] phrase, then drops a now-
        //    orphaned markdown section header that has no surviving body. The
        //    signature phrases are specific to the injected instruction and
        //    never occur in genuine cleaned brain-dump prose, so a real line is
        //    never removed (proven by [ChunkOutputSanitizerTest]).
        out = removeMetaLines(out)
        if (out.isBlank()) return ""

        // Loop so stacked preambles ("Part 2 of 6:\n\nHere is the cleaned text:\n…")
        // peel fully. Bounded iteration count — there is never more than a handful of
        // preamble lines and we must not spin on pathological input.
        var iterations = 0
        while (iterations < MAX_PEEL_ITERATIONS) {
            iterations++
            val before = out

            // 1a) Echoed stitching instruction, PARENTHESIZED form (the exact
            //     shape CleanGenerationService injects: "(You are cleaning part
            //     N of M of a long brain dump. Stay faithful…about parts.)").
            //     The instruction has no nested parens, so consume the whole
            //     leading "(...)" when its body carries the "cleaning part N of
            //     M" signature. Greedy to the closing ')' is exact + safe here.
            out = ECHOED_STITCH_PARENS.replace(out, "").trim()
            if (out != before) continue

            // 1b) Same instruction WITHOUT parens (model dropped them), and/or
            //     a truncated fragment of it. Peel the leading SENTENCE while it
            //     carries a meta-instruction signature ("cleaning part N of M",
            //     "stay faithful to this segment", "meta-commentary about
            //     parts", "re-introduce content from earlier parts", "long
            //     brain dump"). Sentence-granular so a partial instruction the
            //     model truncated still goes, while a real cleaned sentence
            //     (which never contains these phrases) is always preserved.
            val peeled = peelLeadingMetaSentence(out)
            if (peeled != out) {
                out = peeled.trim()
                continue
            }

            // 3) "Part N of M:" / "Part N:" header line.
            out = PART_HEADER_LINE.replace(out, "").trim()
            if (out != before) continue

            // 4) Generic answer-preamble line ("Here is the cleaned text:", etc.).
            out = ANSWER_PREAMBLE_LINE.replace(out, "").trim()
            if (out != before) continue

            // Nothing matched this pass — stable, stop.
            break
        }

        // Trim a leftover leading separator a peeled preamble may have left
        // (a lone ":" / "—" / "-" / "•" + space at the very top). Deliberately
        // does NOT touch "*" or "#" so a legitimately leading markdown bullet
        // ("* item") or bold header ("**Header**") survives untouched.
        out = LEADING_JUNK.replace(out, "").trim()
        return out
    }

    /**
     * Convenience: sanitize each chunk then join with the standard "\n\n" stitch
     * separator. This is the single call site contract for the stitch step so
     * [com.google.ai.edge.gallery.bidet.service.CleanGenerationService] and
     * [ChunkCleaner] can't drift.
     */
    fun stitch(parts: List<String>): String =
        parts.map { stripMetaPreamble(it) }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")

    private const val MAX_PEEL_ITERATIONS = 8

    /**
     * Remove every WHOLE LINE (anywhere in [text], not just the start) whose
     * content carries a [META_SIGNATURE] phrase — this catches the model
     * formatting the injected stitch instruction as mid-document markdown
     * (a "*"/"-" bullet, a "1." list item, or a plain line). A trailing
     * continuation line (an indented wrap of a removed bullet, e.g. the second
     * physical line of "do not re-introduce content / from earlier parts…")
     * is also dropped. Finally, a markdown section header ("**Foo**", "# Foo",
     * "Foo:") left with NO surviving body lines beneath it is dropped too, so
     * an orphaned "**Brain Dump Process**" doesn't linger.
     *
     * Conservative by construction: a line is removed ONLY if it matches the
     * highly specific instruction vocabulary, which never appears in genuine
     * cleaned brain-dump prose. Pinned by [ChunkOutputSanitizerTest].
     */
    private fun removeMetaLines(text: String): String {
        if (!META_SIGNATURE.containsMatchIn(text)) return text
        // Only operate when there ARE multiple physical lines (markdown shape).
        // A single-line "(instruction) real content" is the leading-peel's job —
        // splitting it here would eat the trailing real sentence.
        if (!text.contains('\n')) return text
        val lines = text.split("\n")
        val keep = BooleanArray(lines.size) { true }

        for (i in lines.indices) {
            if (!isPureMetaLine(lines[i])) continue
            keep[i] = false
            // Drop following indented / non-bullet continuation lines that
            // are the wrapped remainder of this removed bullet (the model
            // hard-wraps a long instruction bullet across physical lines).
            var j = i + 1
            while (j < lines.size) {
                val nxt = lines[j]
                val isContinuation = nxt.isNotBlank() &&
                    CONTINUATION_LINE.containsMatchIn(nxt) &&
                    !NEW_BLOCK_LINE.containsMatchIn(nxt)
                if (isContinuation) {
                    keep[j] = false
                    j++
                } else {
                    break
                }
            }
        }

        // Drop a section header whose entire body was removed (orphaned header).
        for (i in lines.indices) {
            if (!keep[i]) continue
            if (!HEADER_LINE.containsMatchIn(lines[i])) continue
            var hasBody = false
            var j = i + 1
            while (j < lines.size) {
                val l = lines[j]
                if (l.isBlank()) { j++; continue }
                if (HEADER_LINE.containsMatchIn(l)) break // next section
                if (keep[j]) { hasBody = true; break }
                j++
            }
            if (!hasBody) keep[i] = false
        }

        val rebuilt = lines.filterIndexed { idx, _ -> keep[idx] }.joinToString("\n")
        // Collapse the 3+ newline gaps that removals can open up.
        return BLANK_RUN.replace(rebuilt, "\n\n").trim()
    }

    /**
     * Is this whole line nothing but the injected instruction (optionally as a
     * markdown bullet / list item)? True only when, after stripping the
     * bullet/number marker, the line CONTAINS a [META_SIGNATURE] phrase AND the
     * text AROUND that phrase is itself instruction vocabulary or punctuation —
     * i.e. there is no genuine non-instruction sentence riding on the same
     * line. This is what keeps "(instruction) The actual content sentence ran
     * long." (real content trailing) from being deleted wholesale: that case
     * has a non-meta clause and is left for the leading-peel to trim precisely.
     */
    private fun isPureMetaLine(line: String): Boolean {
        val body = line.replace(LIST_MARKER, "").trim()
        if (body.isEmpty()) return false
        if (!META_SIGNATURE.containsMatchIn(body)) return false
        // Remove every signature span + generic instruction connective words +
        // punctuation. Whatever survives is "other" content. If essentially
        // nothing real survives, the line is pure instruction.
        var residue = META_SIGNATURE.replace(body, " ")
        residue = INSTRUCTION_FILLER.replace(residue, " ")
        residue = residue.replace(Regex("""[\p{Punct}\s]+"""), " ").trim()
        // ≤ 2 leftover word-ish tokens ⇒ the line was the instruction. A real
        // sentence sharing the line (e.g. "…parts.) The actual content sentence ran
        // long because…") leaves many content words and is NOT removed here.
        val leftoverWords = if (residue.isEmpty()) 0 else residue.split(" ").count { it.isNotBlank() }
        return leftoverWords <= 2
    }

    /** Leading markdown list / bullet marker on a line. */
    private val LIST_MARKER = Regex("""^\s*(?:[*\-+•]\s+|\d+[.)]\s+)""")

    /**
     * Generic connective / filler words that occur INSIDE the injected
     * instruction between [META_SIGNATURE] spans. Stripped (along with the
     * signatures themselves) so [isPureMetaLine] can tell "the residue is
     * empty ⇒ pure instruction" from "real sentence rides this line".
     */
    private val INSTRUCTION_FILLER = Regex(
        """\b(?:you|are|is|of|a|an|the|this|that|only|do|not|and|""" +
            """your|output|with|to|from|content|segment|stay|faithful|""" +
            """re-?introduce|preface|about|earlier|long|brain|dump|part|parts)\b""",
        setOf(RegexOption.IGNORE_CASE),
    )

    /**
     * A continuation line of a wrapped bullet: starts with whitespace OR is a
     * bare prose fragment (no bullet/header marker). Used only to extend a
     * removal that already started on a meta bullet.
     */
    private val CONTINUATION_LINE = Regex("""^(?:\s+\S|\S)""")

    /** A line that begins a NEW block (bullet, number, header) — stops a wrap run. */
    private val NEW_BLOCK_LINE = Regex("""^\s*(?:[*\-+•]\s|\d+[.)]\s|#{1,6}\s|\*\*)""")

    /** Markdown / plain section header: "**Foo**", "# Foo", or "Foo:" alone. */
    private val HEADER_LINE = Regex("""^\s*(?:#{1,6}\s+.+|\*\*[^*]+\*\*\s*|[^*\n:]{1,60}:)\s*$""")

    /** 3+ consecutive newlines (left by line removal) → a single blank line. */
    private val BLANK_RUN = Regex("""\n{3,}""")

    /**
     * Peel the leading SENTENCE (or parenthetical) from [text] iff it carries a
     * meta-instruction signature. Returns [text] unchanged when the leading
     * sentence is real content.
     *
     * Why sentence-granular rather than one mega-regex: the injected instruction
     * is multi-sentence ("…long brain dump. Stay faithful to this segment only —
     * do not re-introduce content from earlier parts and do not preface your
     * output with meta-commentary about parts.") and the model often emits a
     * TRUNCATED prefix of it. Anchoring a single regex on a fixed terminal
     * ("…about parts.") misses truncations and leaks the rest. Peeling whole
     * leading sentences while they match the signature handles every truncation
     * and stacked-preamble shape, and a genuine cleaned sentence never contains
     * these exact phrases so real content is never consumed.
     */
    private fun peelLeadingMetaSentence(text: String): String {
        val t = text.trimStart()
        if (t.isEmpty()) return text

        // Take the first sentence/segment: up to the first sentence terminator
        // (.?!) followed by space/end, OR the first newline, whichever comes
        // first. This is the unit we test for "is it instruction noise?".
        val m = FIRST_SEGMENT.find(t) ?: return text
        val head = m.value
        return if (META_SIGNATURE.containsMatchIn(head)) {
            t.substring(head.length)
        } else {
            text
        }
    }

    /**
     * First sentence/segment of a string: minimal run ending at a sentence
     * terminator + boundary, or a newline, or end of string. `[\s\S]` so a
     * wrapped instruction sentence is still one segment until its real period.
     */
    private val FIRST_SEGMENT = Regex("""[\s\S]*?(?:[.?!](?=\s|$)|\n|$)""")

    /**
     * Distinctive instruction vocabulary. ANY of these in the leading segment
     * marks it as the injected stitch instruction (or its echo / truncation).
     * Deliberately specific multi-word phrases — none occur in real cleaned
     * prose, so this can never eat a user's actual sentence.
     */
    private val META_SIGNATURE = Regex(
        """(?:""" +
            """cleaning\s+part\s+\S+\s+of\s+\S+""" +              // "cleaning part 5 of 6"
            """|stay\s+faithful\s+to\s+(?:this|the)\s+segment""" + // "Stay faithful to this segment"
            """|long\s+brain\s+dump""" +                           // "of a long brain dump"
            """|re-?introduce\s+content""" +                       // "re-introduce content from earlier parts"
            """|from\s+earlier\s+parts""" +
            """|meta-?commentary\s+about\s+parts""" +              // "meta-commentary about parts"
            """|preface\s+your\s+output""" +                       // "do not preface your output"
            """)""",
        setOf(RegexOption.IGNORE_CASE),
    )

    /**
     * PARENTHESIZED echoed instruction: a leading "( … )" whose body contains
     * the "cleaning part <n> of <m>" signature. `[^)]*` on both sides of the
     * signature consumes the whole parenthetical up to its single closing ")"
     * (the injected instruction never nests parens). Trailing "." optional
     * (model sometimes drops the period before/after the paren). Anchored at
     * start; spans newlines because `[^)]` includes `\n`.
     */
    private val ECHOED_STITCH_PARENS = Regex(
        """^\(\s*[^)]*\bcleaning\s+part\s+\S+\s+of\s+\S+[^)]*\)\.?""",
        setOf(RegexOption.IGNORE_CASE),
    )

    /**
     * "Part 5 of 6:" / "Part 5:" / "Part 5 of 6 —" header line. Whole leading
     * line only — must be followed by ":", "—", "-", or end of line so we never
     * eat a real sentence that happens to start with the word "Part".
     */
    private val PART_HEADER_LINE = Regex(
        """^part\s+\d+(?:\s+of\s+\d+)?\s*[:\-—]\s*""",
        setOf(RegexOption.IGNORE_CASE),
    )

    /**
     * Generic LLM answer-preamble the model leads with despite the prompt asking
     * for clean output only. Whole leading line, must end at the colon or line
     * break. Kept tight (explicit verbs) so a real sentence isn't consumed.
     */
    private val ANSWER_PREAMBLE_LINE = Regex(
        """^(?:sure[,!]?\s+|okay[,!]?\s+|ok[,!]?\s+|certainly[,!]?\s+|alright[,!]?\s+)?""" +
            """(?:here(?:'?s| is)|this is|below is)\s+""" +
            """(?:the\s+|your\s+|a\s+)?""" +
            """(?:cleaned(?:[- ]?up)?|reshaped|rewritten|revised|polished|tidied)\s*""" +
            """(?:text|version|note|output|transcript|draft|writeup|write-up)?\s*:\s*""",
        setOf(RegexOption.IGNORE_CASE),
    )

    /** Leftover leading separators / blank lines a peeled preamble can leave. */
    private val LEADING_JUNK = Regex("""^(?:\s*[:\-—•]\s+)+""")
}
