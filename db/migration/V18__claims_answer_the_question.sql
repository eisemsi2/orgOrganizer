-- V18: whether a claim answers its question, or is true but about something else (#29).
--
-- The merge shows what answers the question first and the rest under "Also said"; nothing is dropped. Stored, so
-- that a review rebuilds the same answer and the merge one level up knows which claims were aside.
alter table claims
    add column answers_question boolean not null default true;

comment on column claims.answers_question is
    'False for a claim shown under "Also said": true, but not an answer to its question.';
