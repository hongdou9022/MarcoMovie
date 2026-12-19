CREATE TABLE mutation_guards(token TEXT PRIMARY KEY,ok INTEGER NOT NULL CONSTRAINT cloudtv_mode_guard CHECK(ok=1));
