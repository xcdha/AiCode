-- No entity-table changes: Room uses this migration edge to replace the legacy identity hash.
CREATE TABLE IF NOT EXISTS `migration_history` (
    `version` INTEGER PRIMARY KEY,
    `script_name` TEXT,
    `executed_at` INTEGER
);
