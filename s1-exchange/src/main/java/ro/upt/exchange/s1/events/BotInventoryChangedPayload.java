package ro.upt.exchange.s1.events;

import java.time.Instant;

/**
 * Payload of {@code exchange.bots}: BotInventoryChanged. Produced by ops/TradeMonitor after every trade
 * the market maker takes part in. {@code inventory} is the bot's absolute holding of the stock (not a delta),
 * so S2 can compare it with {@code maxInventory} without knowing the bot's starting shares.
 */
public record BotInventoryChangedPayload(
        long configId,
        long botUserId,
        String symbol,
        long inventory,
        long maxInventory,
        Instant at) {
}
