-- Allow the duel mode. V1 left its check on mode unnamed, and PostgreSQL and H2 invent different
-- names for it, so the column is replaced: dropping a column drops its check on both.
alter table games add column new_mode varchar(16);
update games set new_mode = mode;
alter table games drop column mode;
alter table games rename column new_mode to mode;
alter table games alter column mode set not null;
alter table games add constraint games_mode_check check (mode in ('practice', 'ranked', 'duel'));
