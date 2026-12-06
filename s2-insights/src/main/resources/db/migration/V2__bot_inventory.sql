-- end_inventory is now the bot's real holding at the end of the day, taken from S1's BotInventoryChanged
-- events (it used to be the day's net bought - sold, which ignored the shares the bot started with).
-- NULL = no BotInventoryChanged that day; the query then carries the last known value forward.
ALTER TABLE bot_daily_stats ALTER COLUMN end_inventory DROP NOT NULL;
ALTER TABLE bot_daily_stats ALTER COLUMN end_inventory DROP DEFAULT;
ALTER TABLE bot_daily_stats ADD COLUMN max_inventory BIGINT;
UPDATE bot_daily_stats SET end_inventory = NULL;
