package com.aicoc.core.engine

import com.aicoc.core.Bm25
import com.aicoc.core.Chunk
import com.aicoc.core.Retrieval
import com.aicoc.core.importer.Lorebook

data class LocalSearchHit(
    val bookId: String,
    val bookTitle: String,
    val role: BookRole,
    val heading: String,
    val snippet: String,
    val score: Double,
)

/** 复用现有 Bm25 / Lorebook 的本地资料库全文与词条检索（零网络）。 */
object LibrarySearch {
    private fun snippetOf(text: String, query: String, max: Int = 140): String {
        val clean = text.replace('\n', ' ').trim()
        if (clean.length <= max) return clean
        val q = query.trim()
        val idx = if (q.isEmpty()) -1 else clean.indexOf(q, ignoreCase = true)
        if (idx < 0) return clean.take(max) + "…"
        val start = maxOf(0, idx - max / 3)
        val end = minOf(clean.length, start + max)
        return (if (start > 0) "…" else "") + clean.substring(start, end) + (if (end < clean.length) "…" else "")
    }

    fun search(books: List<Book>, query: String, role: BookRole? = null, limit: Int = 20): List<LocalSearchHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val pool = if (role == null) books else books.filter { it.role == role }
        val hits = mutableListOf<LocalSearchHit>()
        for (b in pool) {
            if (b.title.contains(q, ignoreCase = true)) {
                hits += LocalSearchHit(
                    bookId = b.id,
                    bookTitle = b.title,
                    role = b.role,
                    heading = "标题命中",
                    snippet = snippetOf(b.text.ifEmpty { b.entries.joinToString("；") { it.title } }, q),
                    score = 100.0,
                )
            }
            if (b.kind == BookKind.Lorebook || b.entries.isNotEmpty()) {
                val triggered = Lorebook.trigger(b.entries, q).map { it.id }.toSet()
                for (e in b.entries) {
                    val keyMatch = e.id in triggered || e.title.contains(q, ignoreCase = true) || e.keys.any { it.contains(q, ignoreCase = true) }
                    val bodyMatch = e.content.contains(q, ignoreCase = true)
                    if (keyMatch || bodyMatch) {
                        hits += LocalSearchHit(
                            bookId = b.id,
                            bookTitle = b.title,
                            role = b.role,
                            heading = e.title.ifEmpty { "词条" },
                            snippet = snippetOf(e.content, q),
                            score = if (keyMatch) 60.0 else 30.0,
                        )
                    }
                }
            }
            if (b.text.isNotEmpty()) {
                val chunks: List<Chunk> = Retrieval.splitChunks(b.text)
                if (chunks.isNotEmpty()) {
                    val bm = Bm25(chunks).search(q, 3)
                    for (h in bm) {
                        hits += LocalSearchHit(
                            bookId = b.id,
                            bookTitle = b.title,
                            role = b.role,
                            heading = h.chunk.heading.ifEmpty { "正文" },
                            snippet = snippetOf(h.chunk.text, q),
                            score = h.score,
                        )
                    }
                }
            }
        }
        return hits.sortedByDescending { it.score }.distinctBy { it.bookId to it.heading }.take(limit)
    }
}
