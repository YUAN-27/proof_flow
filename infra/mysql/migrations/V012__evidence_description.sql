ALTER TABLE case_evidence ADD COLUMN description VARCHAR(500) NOT NULL DEFAULT '' AFTER uploaded_by;
