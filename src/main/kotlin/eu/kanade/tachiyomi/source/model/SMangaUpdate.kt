package eu.kanade.tachiyomi.source.model

/** Extension API 1.6 result; flags select which parts the source should refresh. */
class SMangaUpdate(val manga: SManga, val chapters: List<SChapter>)
