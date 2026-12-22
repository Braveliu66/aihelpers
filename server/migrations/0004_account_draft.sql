-- A local operator can prepare a dedicated source identity. No login secrets.
CREATE TABLE source_account_draft (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    label text NOT NULL CHECK (char_length(label) BETWEEN 1 AND 40),
    notices boolean NOT NULL,
    lectures boolean NOT NULL,
    CHECK (notices OR lectures)
);
