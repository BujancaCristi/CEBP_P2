package ro.upt.exchange.s1.trading.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ro.upt.exchange.s1.domain.StockRepository;

/**
 * Closes the trading day at midnight: every stock's last price becomes its {@code previous_close},
 * so the "% change" on the market page and in PriceUpdated events is measured against yesterday,
 * not against the seed price. The zone matches S2's day boundary ({@code INSIGHTS_ZONE}).
 */
@Component
public class DailyCloseJob {

    private static final Logger log = LoggerFactory.getLogger(DailyCloseJob.class);

    private final StockRepository stocks;

    public DailyCloseJob(StockRepository stocks) {
        this.stocks = stocks;
    }

    @Scheduled(cron = "${exchange.daily-close.cron:0 0 0 * * *}", zone = "${exchange.daily-close.zone:Europe/Bucharest}")
    @Transactional
    public void closeDay() {
        int rolled = stocks.rollPreviousClose();
        log.info("Daily close: previous_close rolled forward for {} stocks", rolled);
    }
}
