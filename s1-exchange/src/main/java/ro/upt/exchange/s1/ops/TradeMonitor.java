package ro.upt.exchange.s1.ops;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ro.upt.exchange.s1.config.ExchangeTopics;
import ro.upt.exchange.s1.domain.*;
import ro.upt.exchange.s1.events.BotInventoryChangedPayload;
import ro.upt.exchange.s1.events.EventTypes;
import ro.upt.exchange.s1.platform.EventOutbox;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Looks at every trade, inside the settling transaction, for the things operations care about:
 * <ul>
 *   <li>{@code BotInventoryChanged}: the market maker's real holding after its trade, for S2's report;</li>
 *   <li>{@code BOT_INVENTORY_LIMIT}: a bot BUY that takes its holding to {@code max_inventory}
 *       (Application_Description §3.3 step 3). Raised once per crossing, not on every trade above the limit;</li>
 *   <li>{@code PRICE_SPIKE}: a trade more than {@code exchange.ops.price-spike-pct} away from the
 *       price the stock had before the command. Raised once per command, not once per fill.</li>
 * </ul>
 * Called by trading/TradingEvents after settlement, so the portfolio read here already includes the trade.
 */
@Component
public class TradeMonitor {

    private final BotConfigRepository botConfigs;
    private final AccountRepository accounts;
    private final PortfolioRepository portfolios;
    private final IncidentService incidents;
    private final EventOutbox outbox;
    private final ExchangeTopics topics;
    private final BigDecimal spikePct;

    /** stockId -> the reference price a spike was last raised against (one incident per command). */
    private final Map<Long, BigDecimal> spikeRaisedFor = new ConcurrentHashMap<>();

    public TradeMonitor(BotConfigRepository botConfigs, AccountRepository accounts, PortfolioRepository portfolios,
                        IncidentService incidents, EventOutbox outbox, ExchangeTopics topics,
                        @Value("${exchange.ops.price-spike-pct:5}") BigDecimal spikePct) {
        this.botConfigs = botConfigs;
        this.accounts = accounts;
        this.portfolios = portfolios;
        this.incidents = incidents;
        this.outbox = outbox;
        this.topics = topics;
        this.spikePct = spikePct;
    }

    /**
     * @param stockBefore the stock as loaded before the command, so {@code getValue()} is the price before this trade
     */
    public void afterTrade(Trade trade, Stock stockBefore) {
        checkPriceSpike(trade, stockBefore);
        checkBot(trade.getBuyerUserId(), trade, stockBefore, true);
        checkBot(trade.getSellerUserId(), trade, stockBefore, false);
    }

    private void checkPriceSpike(Trade trade, Stock stock) {
        BigDecimal before = stock.getValue();
        if (before == null || before.signum() <= 0) return;
        BigDecimal movePct = trade.getPrice().subtract(before).abs()
                .multiply(BigDecimal.valueOf(100)).divide(before, 2, RoundingMode.HALF_UP);
        if (movePct.compareTo(spikePct) <= 0) return;
        BigDecimal previous = spikeRaisedFor.put(stock.getId(), before);
        if (previous != null && previous.compareTo(before) == 0) return; // already raised for this command
        incidents.raise(IncidentType.PRICE_SPIKE, IncidentSeverity.MEDIUM, stock.getId(), null, null,
                stock.getSymbol() + " traded at " + trade.getPrice() + ", " + movePct + "% away from " + before,
                Map.of("before", before, "price", trade.getPrice(), "movePct", movePct, "tradeId", trade.getId()));
    }

    private void checkBot(Long userId, Trade trade, Stock stock, boolean bought) {
        if (userId == null) return;
        BotConfig config = botConfigs.findByBotUserIdAndStockId(userId, stock.getId()).orElse(null);
        if (config == null) return;
        long inventory = accounts.findByUserId(userId)
                .flatMap(a -> portfolios.findByAccountIdAndStockId(a.getId(), stock.getId()))
                .map(Portfolio::getQuantity)
                .orElse(0L);
        long max = config.getMaxInventory();

        outbox.add(topics.bots(), stock.getSymbol(), EventTypes.BOT_INVENTORY_CHANGED,
                new BotInventoryChangedPayload(config.getId(), userId, stock.getSymbol(), inventory, max, Instant.now()));

        if (bought && inventory >= max && inventory - trade.getQty() < max) {
            incidents.raise(IncidentType.BOT_INVENTORY_LIMIT, IncidentSeverity.MEDIUM, stock.getId(), null, userId,
                    "Market maker reached its inventory limit on " + stock.getSymbol() + ": holds " + inventory
                            + " of max " + max + " shares; it stops quoting the BUY side",
                    Map.of("inventory", inventory, "maxInventory", max, "configId", config.getId()));
        }
    }
}
