package ro.upt.exchange.bot.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The quoting rules of Application_Description §3.3, as a pure function so they can be unit-tested:
 * <ul>
 *   <li>bid = mid × (1 − spread/2), ask = mid × (1 + spread/2);</li>
 *   <li>above half of {@code maxInventory} both prices move down (the bot sells more easily), below it they
 *       move up; the shift is at most {@code skewFactor} × half the spread;</li>
 *   <li>at {@code maxInventory} the BUY side is not quoted.</li>
 * </ul>
 */
public final class QuotePricer {

    public record Quote(BigDecimal bid, BigDecimal ask, boolean quoteBuy) {}

    private static final BigDecimal TICK = new BigDecimal("0.01");

    private QuotePricer() {}

    public static Quote price(BigDecimal mid, int spreadBps, long inventory, long maxInventory, double skewFactor) {
        BigDecimal halfSpread = BigDecimal.valueOf(spreadBps).divide(BigDecimal.valueOf(20_000), 6, RoundingMode.HALF_UP);

        double halfMax = maxInventory / 2.0;
        double skew = halfMax > 0 ? (inventory - halfMax) / halfMax : 0.0;
        skew = Math.max(-1.0, Math.min(1.0, skew));
        BigDecimal shift = BigDecimal.valueOf(skew * skewFactor).multiply(halfSpread);
        BigDecimal skewedMid = mid.subtract(mid.multiply(shift));

        BigDecimal bid = skewedMid.multiply(BigDecimal.ONE.subtract(halfSpread)).setScale(2, RoundingMode.FLOOR);
        BigDecimal ask = skewedMid.multiply(BigDecimal.ONE.add(halfSpread)).setScale(2, RoundingMode.CEILING);
        if (bid.compareTo(TICK) < 0) bid = TICK;
        if (ask.compareTo(bid) <= 0) ask = bid.add(TICK);
        return new Quote(bid, ask, inventory < maxInventory);
    }
}
