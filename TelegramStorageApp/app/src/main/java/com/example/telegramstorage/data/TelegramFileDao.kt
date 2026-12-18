package com.example.telegramstorage.data

import androidx.paging.PagingSource
import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** Number of files and total bytes stored for one category (see [TelegramFileDao.usageByCategory]). */
data class CategoryUsage(val category: FileCategory, val fileCount: Int, val bytes: Long)

/** Files and bytes for one source tag and category; [tag] null = no tag (see [TelegramFileDao.observeSourceStats]). */
data class SourceStat(val tag: String?, val category: FileCategory, val fileCount: Int, val bytes: Long)

/** A row id with its file name, used to tag existing files from their names. */
data class IdAndName(val id: Long, @ColumnInfo(name = "file_name") val name: String)

@Dao
interface TelegramFileDao {

    @Query(
        "SELECT source_tag AS tag, category AS category, COUNT(*) AS fileCount, COALESCE(SUM(file_size), 0) AS bytes " +
            "FROM telegram_files GROUP BY source_tag, category",
    )
    fun observeSourceStats(): Flow<List<SourceStat>>

    @Query("UPDATE telegram_files SET source_tag = :tag WHERE id IN (:ids)")
    suspend fun setSourceTag(ids: List<Long>, tag: String?)

    @Query("SELECT id AS id, file_name AS file_name FROM telegram_files WHERE source_tag IS NULL")
    suspend fun untaggedNames(): List<IdAndName>

    /**
     * Dusty files (older than [cutoff], not "keep forever"), their bytes, and everything stored, for the home card.
     * The dust test is the same as [ListSql] and [DustPolicy.isDusty]; this is the one place to extend it
     * (for example to leave out files in Quick pass).
     */
    @Query(
        "SELECT " +
            "COALESCE(SUM(CASE WHEN keep_forever = 0 AND COALESCE(last_opened_at, uploaded_at) < :cutoff THEN 1 ELSE 0 END), 0) AS dustFiles, " +
            "COALESCE(SUM(CASE WHEN keep_forever = 0 AND COALESCE(last_opened_at, uploaded_at) < :cutoff THEN file_size ELSE 0 END), 0) AS dustBytes, " +
            "COALESCE(SUM(file_size), 0) AS totalBytes " +
            "FROM telegram_files",
    )
    fun dustSummary(cutoff: Long): Flow<DustSummary>

    /** Dusty files per category (same test as [dustSummary]), so Review can open the category with the most dust. */
    @Query(
        "SELECT category AS category, COUNT(*) AS fileCount, COALESCE(SUM(file_size), 0) AS bytes FROM telegram_files " +
            "WHERE keep_forever = 0 AND COALESCE(last_opened_at, uploaded_at) < :cutoff GROUP BY category",
    )
    suspend fun dustByCategory(cutoff: Long): List<CategoryUsage>

    @Query("SELECT category AS category, COUNT(*) AS fileCount, COALESCE(SUM(file_size), 0) AS bytes FROM telegram_files GROUP BY category")
    suspend fun usageByCategory(): List<CategoryUsage>

    /** Same numbers as [usageByCategory], kept up to date (the Home tiles). */
    @Query("SELECT category AS category, COUNT(*) AS fileCount, COALESCE(SUM(file_size), 0) AS bytes FROM telegram_files GROUP BY category")
    fun usageByCategoryFlow(): Flow<List<CategoryUsage>>

    /** The [limit] newest files across all categories (Home "Recent activity"); same order as the category lists. */
    @Query("SELECT * FROM telegram_files ORDER BY COALESCE(taken_at, uploaded_at) DESC, id DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<TelegramFile>>

    /**
     * When each file was taken (or uploaded, if unknown) from [from] (inclusive) to [to] (exclusive), in epoch millis.
     * The Calendar marks the days of a month from this; it is light on purpose (no thumbnails are loaded).
     */
    @Query(
        "SELECT COALESCE(taken_at, uploaded_at) FROM telegram_files " +
            "WHERE COALESCE(taken_at, uploaded_at) >= :from AND COALESCE(taken_at, uploaded_at) < :to",
    )
    fun displayTimesBetween(from: Long, to: Long): Flow<List<Long>>

    /** Files whose date ([TelegramFile.displayDate]) lies in [from] (inclusive) .. [to] (exclusive), newest first (one Calendar day). */
    @Query(
        "SELECT * FROM telegram_files WHERE COALESCE(taken_at, uploaded_at) >= :from AND COALESCE(taken_at, uploaded_at) < :to " +
            "ORDER BY COALESCE(taken_at, uploaded_at) DESC, id DESC",
    )
    fun filesBetween(from: Long, to: Long): Flow<List<TelegramFile>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(file: TelegramFile): Long

    /** Returns -1 (and changes nothing) if a row with the same content hash already exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(file: TelegramFile): Long

    @Query("SELECT * FROM telegram_files WHERE content_hash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): TelegramFile?

    /** Which of [hashes] (callers pass at most 100) already belong to a stored row. */
    @Query("SELECT content_hash FROM telegram_files WHERE content_hash IN (:hashes)")
    suspend fun existingHashes(hashes: List<String>): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(files: List<TelegramFile>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(files: List<TelegramFile>)

    @Update
    suspend fun update(file: TelegramFile)

    @Query("UPDATE telegram_files SET local_path = :path, status = :status WHERE id = :id")
    suspend fun setLocalPath(id: Long, path: String?, status: FileStatus)

    /** Photos still to be scanned for text: in Telegram, not scanned yet, newest first. */
    @Query(
        "SELECT * FROM telegram_files WHERE category = 'IMAGES' AND ocr_text IS NULL AND message_id > 0 " +
            "AND file_size <= :maxBytes ORDER BY COALESCE(taken_at, uploaded_at) DESC, id DESC LIMIT :limit",
    )
    suspend fun nextForOcr(limit: Int, maxBytes: Long): List<TelegramFile>

    /** Saves the words found in a photo (empty text = scanned, nothing found). */
    @Query("UPDATE telegram_files SET ocr_text = :text WHERE id = :id")
    suspend fun setOcrText(id: Long, text: String)

    @Query("SELECT COUNT(*) FROM telegram_files WHERE category = 'IMAGES' AND ocr_text IS NULL AND message_id > 0")
    suspend fun countWaitingForOcr(): Int

    @Delete
    suspend fun delete(file: TelegramFile)

    @Query("DELETE FROM telegram_files")
    suspend fun deleteAll()

    @Query("SELECT * FROM telegram_files WHERE category = :category ORDER BY COALESCE(taken_at, uploaded_at) DESC")
    fun filesByCategory(category: FileCategory): Flow<List<TelegramFile>>

    /** Same order as [filesByCategory] (id breaks ties so paging is stable), loaded page by page. */
    @Query("SELECT * FROM telegram_files WHERE category = :category ORDER BY COALESCE(taken_at, uploaded_at) DESC, id DESC")
    fun pagingByCategory(category: FileCategory): PagingSource<Int, TelegramFile>

    /** Files of [category] whose name contains [escapedQuery] (already passed through escapeLike). */
    @Query(
        "SELECT * FROM telegram_files WHERE category = :category AND " +
            "(file_name LIKE '%' || :escapedQuery || '%' ESCAPE '\\' OR ocr_text LIKE '%' || :escapedQuery || '%' ESCAPE '\\' OR source_tag LIKE '%' || :escapedQuery || '%' ESCAPE '\\') " +
            "ORDER BY COALESCE(taken_at, uploaded_at) DESC, id DESC",
    )
    fun searchPagingByCategory(category: FileCategory, escapedQuery: String): PagingSource<Int, TelegramFile>

    /** Files of any category whose name contains [escapedQuery] (already passed through escapeLike). */
    @Query(
        "SELECT * FROM telegram_files WHERE " +
            "(file_name LIKE '%' || :escapedQuery || '%' ESCAPE '\\' OR ocr_text LIKE '%' || :escapedQuery || '%' ESCAPE '\\' OR source_tag LIKE '%' || :escapedQuery || '%' ESCAPE '\\') " +
            "ORDER BY COALESCE(taken_at, uploaded_at) DESC, id DESC",
    )
    fun searchPagingAll(escapedQuery: String): PagingSource<Int, TelegramFile>

    @Query("SELECT * FROM telegram_files ORDER BY COALESCE(taken_at, uploaded_at) DESC")
    fun allFiles(): Flow<List<TelegramFile>>

    @Query("SELECT * FROM telegram_files WHERE id = :id")
    suspend fun findById(id: Long): TelegramFile?

    @Query("SELECT * FROM telegram_files WHERE file_id = :fileId")
    suspend fun findByFileId(fileId: String): TelegramFile?

    @Query("SELECT * FROM telegram_files WHERE channel_id = :channelId")
    suspend fun filesInChannel(channelId: Long): List<TelegramFile>

    @Query("SELECT count(*) FROM telegram_files WHERE channel_id = :channelId")
    suspend fun countInChannel(channelId: Long): Int

    /** Which of [ids] are already stored for [channelId] (callers pass at most 100 ids). */
    @Query("SELECT message_id FROM telegram_files WHERE channel_id = :channelId AND message_id IN (:ids)")
    suspend fun existingMessageIds(channelId: Long, ids: List<Long>): List<Long>

    /** Next [limit] rows of the channel after [afterMessageId], oldest message first (for the rolling deletion check). */
    @Query("SELECT * FROM telegram_files WHERE channel_id = :channelId AND message_id > :afterMessageId ORDER BY message_id ASC LIMIT :limit")
    suspend fun filesInChannelAfter(channelId: Long, afterMessageId: Long, limit: Int): List<TelegramFile>

    @Query("UPDATE telegram_files SET thumb_file_id = :thumbId, mini_thumb = :mini WHERE id = :id")
    suspend fun setThumb(id: Long, thumbId: String?, mini: String?)

    @Delete
    suspend fun deleteFiles(files: List<TelegramFile>)

    /** The category list with any filter/sort ([ListSql.list]); invalidates when the table changes. */
    @RawQuery(observedEntities = [TelegramFile::class])
    fun pagingRaw(query: androidx.sqlite.db.SupportSQLiteQuery): PagingSource<Int, TelegramFile>

    /** The timeline months ([ListSql.months]). */
    @RawQuery
    suspend fun monthBucketsRaw(query: androidx.sqlite.db.SupportSQLiteQuery): List<MonthBucket>

    @Query("UPDATE telegram_files SET last_opened_at = :at WHERE id = :id")
    suspend fun setLastOpened(id: Long, at: Long)

    @Query("UPDATE telegram_files SET keep_forever = :keep WHERE id IN (:ids)")
    suspend fun setKeepForever(ids: List<Long>, keep: Boolean)

    @Query("SELECT count(*) FROM telegram_files WHERE category = :category")
    suspend fun countByCategory(category: FileCategory): Int

    /** Names of files that are in Telegram and carry the hash of their original bytes ("Free up space"). */
    @Query("SELECT DISTINCT file_name FROM telegram_files WHERE content_hash IS NOT NULL AND message_id > 0")
    suspend fun uploadedNamesWithHash(): List<String>

    /** Rows in Telegram whose original-bytes hash is one of [hashes] (keep [hashes] under 900 entries). */
    @Query("SELECT * FROM telegram_files WHERE content_hash IN (:hashes) AND message_id > 0")
    suspend fun uploadedByHashes(hashes: List<String>): List<TelegramFile>
}
