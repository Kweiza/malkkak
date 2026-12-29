package app.malgyeol.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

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

private fun SQLiteConnection.execAll(statements: List<String>) = statements.forEach { execSQL(it.trimIndent()) }
