-- "ranked" now means two bots with four seats each (called duel for a short while); one seat per
-- bot is "mixed". Rename the games already played accordingly.
alter table games drop constraint games_mode_check;
update games set mode = case mode when 'ranked' then 'mixed' when 'duel' then 'ranked' else mode end;
alter table games add constraint games_mode_check check (mode in ('practice', 'ranked', 'mixed'));
