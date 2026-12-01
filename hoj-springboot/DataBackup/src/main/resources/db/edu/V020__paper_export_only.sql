CREATE TABLE IF NOT EXISTS edu_paper_export_only (
    cid BIGINT UNSIGNED NOT NULL PRIMARY KEY,
    CONSTRAINT fk_paper_export_policy FOREIGN KEY (cid) REFERENCES edu_paper_deferred(cid) ON DELETE CASCADE
) ENGINE=InnoDB;
