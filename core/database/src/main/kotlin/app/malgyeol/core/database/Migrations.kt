package app.malgyeol.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import app.malgyeol.core.database.model.toTermText

/**
 * 1 → 2: 고친 것을 원본과 따로 두고, 고치기를 묶음으로 기록하고, 용어 사전을 더한다.
 *
 * 표를 다시 만드는 두 곳은 Room 이 시키는 순서대로 한다(새 표, 옮기기, 옛 표 지우기, 이름 바꾸기).
 * Room 은 마이그레이션이 끝난 뒤에 외래 키를 켜므로 옛 표를 지워도 딸린 행은 지워지지 않는다.
 */
internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) = connection.execAll(STATEMENTS)

    private val STATEMENTS = listOf(
        // 사람이 나눠 만든 화자는 모델의 칸 번호가 없다. SQLite 는 NOT NULL 을 그 자리에서 풀지 못한다.
        """
        CREATE TABLE `_new_speakers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `run_id` INTEGER NOT NULL,
        `slot` INTEGER, `name` TEXT, `merged_into` INTEGER,
        FOREIGN KEY(`run_id`) REFERENCES `processing_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE ,
        FOREIGN KEY(`merged_into`) REFERENCES `speakers`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )
        """,
        "INSERT INTO `_new_speakers` (`id`,`run_id`,`slot`,`name`,`merged_into`) SELECT `id`,`run_id`,`slot`,`name`,`merged_into` FROM `speakers`",
        "DROP TABLE `speakers`",
        "ALTER TABLE `_new_speakers` RENAME TO `speakers`",
        "CREATE UNIQUE INDEX `index_speakers_run_id_slot` ON `speakers` (`run_id`, `slot`)",
        "CREATE INDEX `index_speakers_merged_into` ON `speakers` (`merged_into`)",

        "ALTER TABLE `utterances` ADD COLUMN `edited_speaker_set` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `utterances` ADD COLUMN `edited_speaker_id` INTEGER REFERENCES `speakers`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL",
        "ALTER TABLE `utterances` ADD COLUMN `split_from` INTEGER REFERENCES `utterances`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE",
        "CREATE INDEX `index_utterances_edited_speaker_id` ON `utterances` (`edited_speaker_id`)",
        "CREATE INDEX `index_utterances_split_from` ON `utterances` (`split_from`)",

        """
        CREATE TABLE `edits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `run_id` INTEGER NOT NULL,
        `kind` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `undone_at` INTEGER,
        FOREIGN KEY(`run_id`) REFERENCES `processing_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )
        """,
        "CREATE INDEX `index_edits_run_id` ON `edits` (`run_id`)",
        // 옛 기록은 하나가 고치기 한 번이었다. 같은 번호로 묶음을 만든다.
        """
        INSERT INTO `edits` (`id`,`run_id`,`kind`,`created_at`)
        SELECT old.`id`, said.`run_id`, CASE old.`source` WHEN 'DICTIONARY' THEN 'DICTIONARY' ELSE 'TEXT' END, old.`created_at`
        FROM `utterance_edits` AS old JOIN `utterances` AS said ON said.`id` = old.`utterance_id`
        """,
        """
        CREATE TABLE `_new_utterance_edits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `edit_id` INTEGER NOT NULL,
        `utterance_id` INTEGER NOT NULL,
        `previous_text` TEXT, `previous_speaker_set` INTEGER NOT NULL DEFAULT 0, `previous_speaker_id` INTEGER,
        `new_text` TEXT, `new_speaker_set` INTEGER NOT NULL DEFAULT 0, `new_speaker_id` INTEGER,
        FOREIGN KEY(`edit_id`) REFERENCES `edits`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE ,
        FOREIGN KEY(`utterance_id`) REFERENCES `utterances`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )
        """,
        """
        INSERT INTO `_new_utterance_edits` (`id`,`edit_id`,`utterance_id`,`previous_text`,`new_text`)
        SELECT `id`,`id`,`utterance_id`,`previous_text`,`new_text` FROM `utterance_edits`
        """,
        "DROP TABLE `utterance_edits`",
        "ALTER TABLE `_new_utterance_edits` RENAME TO `utterance_edits`",
        "CREATE INDEX `index_utterance_edits_edit_id` ON `utterance_edits` (`edit_id`)",
        "CREATE INDEX `index_utterance_edits_utterance_id` ON `utterance_edits` (`utterance_id`)",
        """
        CREATE TABLE `speaker_edits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `edit_id` INTEGER NOT NULL,
        `speaker_id` INTEGER NOT NULL, `previous_name` TEXT, `previous_merged_into` INTEGER, `new_name` TEXT, `new_merged_into` INTEGER,
        FOREIGN KEY(`edit_id`) REFERENCES `edits`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE ,
        FOREIGN KEY(`speaker_id`) REFERENCES `speakers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )
        """,
        "CREATE INDEX `index_speaker_edits_edit_id` ON `speaker_edits` (`edit_id`)",
        "CREATE INDEX `index_speaker_edits_speaker_id` ON `speaker_edits` (`speaker_id`)",

        """
        CREATE TABLE `dictionary_terms` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, `folder_id` INTEGER,
        FOREIGN KEY(`folder_id`) REFERENCES `folders`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )
        """,
        "CREATE INDEX `index_dictionary_terms_folder_id` ON `dictionary_terms` (`folder_id`)",
        """
        CREATE TABLE `dictionary_aliases` (`term_id` INTEGER NOT NULL, `text` TEXT NOT NULL, PRIMARY KEY(`term_id`, `text`),
        FOREIGN KEY(`term_id`) REFERENCES `dictionary_terms`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )
        """,
    )
}

/** 2 → 3: 발화마다 원문을 함께 적는다. 단어와 구간은 그대로 두고 거기서 옮겨 적기만 한다. */
internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override suspend fun migrate(connection: SQLiteConnection) = connection.execAll(STATEMENTS)

    private val STATEMENTS = listOf(
        "ALTER TABLE `utterances` ADD COLUMN `original_text` TEXT NOT NULL DEFAULT ''",
        """
        UPDATE `utterances` SET `original_text` = COALESCE(
            CASE WHEN `piece` IS NULL THEN (
                SELECT group_concat(word.`text`, ' ' ORDER BY word.`ordinal`) FROM `words` AS word
                WHERE word.`run_id` = `utterances`.`run_id` AND word.`ordinal` BETWEEN `utterances`.`first_word` AND `utterances`.`last_word`
            ) ELSE (
                SELECT trim(heard.`text`, char(9, 10, 13, 32)) FROM `transcript_pieces` AS heard
                WHERE heard.`run_id` = `utterances`.`run_id` AND heard.`ordinal` = `utterances`.`piece`
            ) END, '')
        """,
    )
}

/**
 * 3 → 4: 용어 사전을 자주 쓰는 단어로 합친다. 표는 그대로 쓰고, 엔진이 완성형 한글만 알아보므로 적힌 꼴만 맞춘다.
 *
 * 전사마다 단어장을 쓸지, 시작할 때의 단어장, 바꿔 적은 자리도 적기 시작한다. 하던 전사는 단어 없이 만들던 것이라
 * 적어 둔 단어장이 없고, 그대로 이어진다.
 */
internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execAll(STATEMENTS)
        connection.rewrite("SELECT `id`, `text` FROM `dictionary_terms`") { id, _, new ->
            run("UPDATE `dictionary_terms` SET `text` = ? WHERE `id` = ?", new, id)
        }
        connection.rewrite("SELECT `term_id`, `text` FROM `dictionary_aliases`") { id, old, new ->
            // 완성형으로 적은 같은 말이 이미 있으면 하나만 남는다.
            run("INSERT OR IGNORE INTO `dictionary_aliases` (`term_id`, `text`) VALUES (?, ?)", id, new)
            run("DELETE FROM `dictionary_aliases` WHERE `term_id` = ? AND `text` = ?", id, old)
        }
    }

    private val STATEMENTS = listOf(
        "ALTER TABLE `processing_runs` ADD COLUMN `uses_words` INTEGER NOT NULL DEFAULT 1",
        """
        CREATE TABLE `run_words` (`run_id` INTEGER NOT NULL, `words` TEXT NOT NULL, PRIMARY KEY(`run_id`),
        FOREIGN KEY(`run_id`) REFERENCES `processing_runs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )
        """,
        """
        CREATE TABLE `word_changes` (`run_id` INTEGER NOT NULL, `ordinal` INTEGER NOT NULL, `piece` INTEGER NOT NULL,
        `text_start` INTEGER NOT NULL, `text_end` INTEGER NOT NULL, `first_word` INTEGER, `last_word` INTEGER,
        `word` TEXT NOT NULL, `original` TEXT NOT NULL, `score_gap` REAL NOT NULL, PRIMARY KEY(`run_id`, `ordinal`),
        FOREIGN KEY(`run_id`, `piece`) REFERENCES `transcript_pieces`(`run_id`, `ordinal`) ON UPDATE NO ACTION ON DELETE CASCADE )
        """,
        "CREATE INDEX `index_word_changes_run_id_piece` ON `word_changes` (`run_id`, `piece`)",
    )
}

/** 4 → 5: 휴지통. 있던 녹음은 모두 휴지통 밖에 있다. */
internal val MIGRATION_4_5 = object : Migration(4, 5) {
    override suspend fun migrate(connection: SQLiteConnection) = connection.execAll(STATEMENTS)

    private val STATEMENTS = listOf(
        "ALTER TABLE `recordings` ADD COLUMN `trashed_at` INTEGER",
        """
        CREATE TABLE `trash_clock` (`id` INTEGER NOT NULL, `millis` INTEGER NOT NULL, `boot` INTEGER NOT NULL,
        `elapsed_ms` INTEGER NOT NULL, `network_ms` INTEGER, PRIMARY KEY(`id`))
        """,
    )
}

/**
 * 5 → 6: 구간마다 실제로 계산한 장치를 적는다. 앞서 만든 구간은 어디서 돌았는지 알 길이 없어 비워 둔다.
 * 단계 전체의 장치(`used_device`)는 그대로 있다.
 */
internal val MIGRATION_5_6 = object : Migration(5, 6) {
    override suspend fun migrate(connection: SQLiteConnection) = connection.execAll(STATEMENTS)

    private val STATEMENTS = listOf(
        "ALTER TABLE `transcript_pieces` ADD COLUMN `device` TEXT",
        "ALTER TABLE `transcript_pieces` ADD COLUMN `accelerator_share` REAL",
    )
}

/**
 * 6 → 7: NPU 로 전사하기. 어느 모델을 올렸고 이어서 몇 번 실패했는지 적는다.
 *
 * 고른 장치(`requested_device`)는 지운다. 한 녹음을 한 장치로만 하던 때에 이어서 하려고 둔 것이고 화면에는 나온 적이 없다.
 */
internal val MIGRATION_6_7 = object : Migration(6, 7) {
    override suspend fun migrate(connection: SQLiteConnection) = connection.execAll(STATEMENTS)

    private val STATEMENTS = listOf(
        "ALTER TABLE `processing_runs` ADD COLUMN `npu_model_id` TEXT",
        "ALTER TABLE `processing_runs` ADD COLUMN `npu_model_revision` TEXT",
        "ALTER TABLE `processing_runs` ADD COLUMN `npu_model_sha256` TEXT",
        "ALTER TABLE `processing_runs` ADD COLUMN `npu_failures` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `processing_runs` DROP COLUMN `requested_device`",
    )
}

/** 7 → 8: 빠진 말 다시 듣기. 앞서 시작한 전사는 모두 다시 듣지 않던 것이라 되찾은 단어도 없다. */
internal val MIGRATION_7_8 = object : Migration(7, 8) {
    override suspend fun migrate(connection: SQLiteConnection) = connection.execAll(STATEMENTS)

    private val STATEMENTS = listOf(
        "ALTER TABLE `processing_runs` ADD COLUMN `rehears_missed` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `words` ADD COLUMN `is_recovered` INTEGER NOT NULL DEFAULT 0",
    )
}

/** [query] 가 준 (번호, 글) 가운데 꼴이 달라질 것만 [write] 로 고친다. */
private fun SQLiteConnection.rewrite(query: String, write: SQLiteConnection.(id: Long, old: String, new: String) -> Unit) {
    val rows = prepare(query).use { row -> buildList { while (row.step()) add(row.getLong(0) to row.getText(1)) } }
    for ((id, old) in rows) {
        val new = old.toTermText()
        if (new != old && new.isNotEmpty()) write(id, old, new)
    }
}

private fun SQLiteConnection.run(sql: String, vararg values: Any) = prepare(sql).use { statement ->
    values.forEachIndexed { i, value ->
        if (value is Long) statement.bindLong(i + 1, value) else statement.bindText(i + 1, value as String)
    }
    statement.step()
}

private fun SQLiteConnection.execAll(statements: List<String>) = statements.forEach { execSQL(it.trimIndent()) }
