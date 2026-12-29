package com.github.tor1ant.govnach.archive

import com.github.tor1ant.govnach.ui.media.FileKind
import com.github.tor1ant.govnach.ui.media.formatSizeKb
import com.github.tor1ant.govnach.ui.media.kind
import com.github.tor1ant.govnach.ui.util.htmlToPlainText
import org.openapitools.client.models.FileModel
import org.openapitools.client.models.Post
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Имя HTML-страницы внутри архива: её можно открыть в браузере без приложения. */
const val THREAD_ARCHIVE_HTML_ENTRY = "thread.html"

/**
 * Собирает автономную HTML-страницу треда для просмотра в браузере.
 *
 * Страница лежит в корне архива рядом с папками media/ и thumbs/, поэтому ссылки
 * на вложения относительные и работают после распаковки zip без сети. Текст
 * комментариев экранируется, разметка двача превращается в безопасный текст,
 * а кросспосты >>N становятся ссылками на посты внутри страницы.
 */
fun buildThreadArchiveHtml(manifest: ThreadArchiveManifest): String {
    val mediaByKey = manifest.media.associateBy { mediaKey(it.postNum, it.fileIndex) }
    val title = manifest.threadSubject.ifBlank { "Тред /${manifest.boardId}/${manifest.threadNum}" }
    val originalUrl = "https://2ch.hk/${manifest.boardId}/res/${manifest.threadNum}.html"

    return buildString {
        appendLine("<!DOCTYPE html>")
        appendLine("<html lang='ru'>")
        appendLine("<head>")
        appendLine("<meta charset='utf-8'>")
        appendLine("<meta name='viewport' content='width=device-width, initial-scale=1'>")
        appendLine("<title>${escapeHtml(title)} — /${escapeHtml(manifest.boardId)}/</title>")
        appendLine("<style>")
        append(THREAD_ARCHIVE_CSS)
        appendLine("</style>")
        appendLine("</head>")
        appendLine("<body>")
        appendLine("<div class='thread'>")
        appendLine("<header class='thread-header'>")
        appendLine("<h1>${escapeHtml(title)}</h1>")
        appendLine("<div class='meta'>")
        appendLine("<span class='board'>/${escapeHtml(manifest.boardId)}/${manifest.threadNum}</span>")
        if (manifest.boardName.isNotBlank()) {
            appendLine("<span>${escapeHtml(manifest.boardName)}</span>")
        }
        appendLine("<span>Постов: ${manifest.posts.size}</span>")
        appendLine("<span>Сохранено: ${escapeHtml(formatArchiveDate(manifest.savedAtMillis))}</span>")
        appendLine("<a href='${escapeHtml(originalUrl)}' rel='noreferrer'>Оригинал на 2ch.hk</a>")
        appendLine("</div>")
        appendLine("</header>")
        appendLine("<main>")
        manifest.posts.forEach { post -> appendPost(post, mediaByKey) }
        appendLine("</main>")
        appendLine("<footer class='thread-footer'>Архив Govnach · снимок треда на ${escapeHtml(formatArchiveDate(manifest.savedAtMillis))}</footer>")
        appendLine("</div>")
        appendLine("</body>")
        appendLine("</html>")
    }
}

/** Экранирование текста и значений атрибутов: пользовательский текст не становится разметкой. */
internal fun escapeHtml(text: String): String = buildString(text.length + 16) {
    for (ch in text) {
        when (ch.code) {
            38 -> append("&amp;")
            60 -> append("&lt;")
            62 -> append("&gt;")
            34 -> append("&quot;")
            39 -> append("&#39;")
            else -> append(ch)
        }
    }
}

/** Текст комментария для HTML: экранирование, ссылки на кросспосты и URL, переносы строк. */
internal fun commentToHtml(text: String): String {
    val escaped = escapeHtml(text)
    val withReferences = CROSSPOST_REGEX.replace(escaped) { match ->
        val num = match.groupValues[1]
        "<a class='ref' href='#post-$num'>&gt;&gt;$num</a>"
    }
    val withLinks = URL_REGEX.replace(withReferences) { match ->
        var url = match.value
        var suffix = ""
        // Хвостовую пунктуацию не втягиваем в ссылку.
        while (url.isNotEmpty() && url.last() in ".,;:!?") {
            suffix = url.last() + suffix
            url = url.dropLast(1)
        }
        "<a href='$url' rel='noreferrer'>$url</a>$suffix"
    }
    return withLinks.replace("\n", "<br>")
}

private fun StringBuilder.appendPost(post: Post, mediaByKey: Map<String, ArchivedMedia>) {
    val isOp = post.parent == 0
    val classes = if (isOp) "post op" else "post"
    appendLine("<article class='$classes' id='post-${post.num}'>")
    appendLine("<div class='post-head'>")
    appendLine("<a class='post-num' href='#post-${post.num}'>№ ${post.num}</a>")
    appendLine("<span class='name'>${escapeHtml(authorOf(post))}</span>")
    if (post.sticky > 0 && isOp) appendLine("<span class='badge'>📌 закреплён</span>")
    if (post.closed > 0 && isOp) appendLine("<span class='badge'>🔒 закрыт</span>")
    appendLine("<span class='date'>${escapeHtml(post.date)}</span>")
    appendLine("</div>")

    val subject = post.subject?.ifEmpty { null }
    if (subject != null) {
        appendLine("<h2 class='subject'>${escapeHtml(subject)}</h2>")
    }

    val comment = post.comment.htmlToPlainText()
    if (comment.isNotEmpty()) {
        appendLine("<div class='comment'>${commentToHtml(comment)}</div>")
    }

    val files = post.files.orEmpty()
    if (files.isNotEmpty()) {
        appendLine("<div class='files'>")
        files.forEachIndexed { index, file ->
            val media = mediaByKey[mediaKey(post.num, index)]
            appendFile(file, media?.originalEntry, media?.thumbnailEntry)
        }
        appendLine("</div>")
    }

    val likes = post.likes ?: 0
    val dislikes = post.dislikes ?: 0
    if (likes != 0 || dislikes != 0) {
        appendLine("<div class='likes'>👍 $likes · 👎 $dislikes</div>")
    }
    appendLine("</article>")
}

private fun authorOf(post: Post): String = buildString {
    append(post.name?.ifEmpty { null } ?: "Аноним")
    post.trip?.ifEmpty { null }?.let { trip ->
        append(' ')
        append(trip)
    }
}

private fun StringBuilder.appendFile(file: FileModel, original: String?, thumbnail: String?) {
    val label = escapeHtml(file.displayname.ifEmpty { file.name }.ifEmpty { "файл" })
    val dimensions = if (file.width > 0 && file.height > 0) " · ${file.width}×${file.height}" else ""
    val meta = "$label · ${formatSizeKb(file.propertySize)}$dimensions"

    appendLine("<figure class='file'>")
    when (file.kind()) {
        FileKind.Video -> {
            if (original == null) {
                appendMissing(label)
            } else {
                append("<video controls preload='metadata' src='${escapeHtml(original)}'")
                if (thumbnail != null) append(" poster='${escapeHtml(thumbnail)}'")
                appendLine("></video>")
                appendLine("<figcaption>$meta · <a href='${escapeHtml(original)}'>открыть файл</a></figcaption>")
            }
        }

        FileKind.Audio -> {
            if (original == null) {
                appendMissing(label)
            } else {
                appendLine("<audio controls preload='metadata' src='${escapeHtml(original)}'></audio>")
                appendLine("<figcaption>$meta · <a href='${escapeHtml(original)}'>открыть файл</a></figcaption>")
            }
        }

        FileKind.Image, FileKind.Sticker -> {
            val image = thumbnail ?: original
            if (image == null) {
                appendMissing(label)
            } else {
                val full = original?.takeIf { it != image }
                if (full != null) {
                    appendLine("<a href='${escapeHtml(full)}' target='_blank' rel='noreferrer'><img src='${escapeHtml(image)}' alt='$label' loading='lazy'></a>")
                } else {
                    appendLine("<img src='${escapeHtml(image)}' alt='$label' loading='lazy'>")
                }
                appendLine("<figcaption>$meta</figcaption>")
            }
        }

        FileKind.Other -> {
            val link = original ?: thumbnail
            if (link == null) {
                appendMissing(label)
            } else {
                appendLine("<div class='file-link'>📎 <a href='${escapeHtml(link)}'>$label</a></div>")
                appendLine("<figcaption>$meta</figcaption>")
            }
        }
    }
    appendLine("</figure>")
}

private fun StringBuilder.appendMissing(label: String) {
    appendLine("<div class='missing'>📎 $label — файл не сохранён в архиве</div>")
}

private fun formatArchiveDate(millis: Long): String {
    if (millis <= 0L) return "дата неизвестна"
    return runCatching {
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(millis))
    }.getOrDefault("дата неизвестна")
}

private val CROSSPOST_REGEX = Regex("&gt;&gt;(\\d+)")
private val URL_REGEX = Regex("https?://[^\\s<]+")

/** Стили встроены в страницу: архив открывается офлайн, без внешних файлов. */
private val THREAD_ARCHIVE_CSS = """
    :root {
      color-scheme: light dark;
      --bg: #f4f1ec;
      --card: #ffffff;
      --text: #1c1b18;
      --muted: #6b665e;
      --accent: #c55a12;
      --border: #e0d9cf;
      --op: #fff6ec;
      --op-border: #e8b27d;
    }
    @media (prefers-color-scheme: dark) {
      :root {
        --bg: #141311;
        --card: #1e1c19;
        --text: #ece7df;
        --muted: #a59e92;
        --accent: #ff9d4d;
        --border: #35312b;
        --op: #261e15;
        --op-border: #7a4b21;
      }
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      background: var(--bg);
      color: var(--text);
      font: 16px/1.5 system-ui, -apple-system, "Segoe UI", Roboto, Arial, sans-serif;
    }
    .thread { max-width: 920px; margin: 0 auto; padding: 24px 16px 48px; }
    .thread-header { margin-bottom: 20px; }
    .thread-header h1 { font-size: 24px; margin: 0 0 8px; overflow-wrap: anywhere; }
    .meta {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 8px 14px;
      color: var(--muted);
      font-size: 14px;
    }
    .meta .board { color: var(--accent); font-weight: 600; }
    .meta a { color: var(--accent); }
    .post {
      background: var(--card);
      border: 1px solid var(--border);
      border-radius: 12px;
      padding: 14px 16px;
      margin-bottom: 12px;
    }
    .post.op { background: var(--op); border-color: var(--op-border); }
    .post:target { outline: 2px solid var(--accent); }
    .post-head { display: flex; flex-wrap: wrap; align-items: baseline; gap: 8px; font-size: 14px; }
    .post-num { color: var(--accent); font-weight: 600; text-decoration: none; }
    .post-head .name { font-weight: 600; }
    .post-head .badge { font-size: 12px; color: var(--muted); }
    .post-head .date { margin-left: auto; color: var(--muted); font-size: 12px; }
    .subject { margin: 10px 0 4px; font-size: 18px; }
    .comment { margin-top: 8px; overflow-wrap: anywhere; }
    .comment a { color: var(--accent); }
    .files { display: flex; flex-direction: column; gap: 12px; margin-top: 12px; }
    .file { margin: 0; }
    .file img { display: block; max-width: 100%; max-height: 70vh; border-radius: 8px; border: 1px solid var(--border); }
    .file video { display: block; max-width: 100%; max-height: 70vh; border-radius: 8px; border: 1px solid var(--border); background: #000; }
    .file audio { width: 100%; }
    .file figcaption { margin-top: 4px; color: var(--muted); font-size: 12px; overflow-wrap: anywhere; }
    .file figcaption a { color: var(--accent); }
    .missing, .file-link { color: var(--muted); font-size: 14px; }
    .file-link a { color: var(--accent); }
    .likes { margin-top: 8px; color: var(--muted); font-size: 12px; }
    .thread-footer { margin-top: 28px; text-align: center; color: var(--muted); font-size: 12px; }
""".trimIndent()
