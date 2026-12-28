-- V16: a case nobody could answer ends 'unanswered' (#16).
--
-- 'failed' read as a system error, but it was also what a case got when the org simply couldn't answer: the asked
-- node declined, every statement was withheld, or the deadline passed with nothing to send. Those now end
-- 'unanswered'; 'failed' stays for system errors (the workflow couldn't start, or failed).

alter table cases drop constraint cases_status_check;
alter table cases add constraint cases_status_check
    check (status in ('open', 'answered', 'partially_answered', 'unanswered', 'cancelled', 'failed'));
