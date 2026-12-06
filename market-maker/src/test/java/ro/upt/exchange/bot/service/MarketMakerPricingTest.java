package ro.upt.exchange.bot.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the market maker's quote pricing (Application_Description §3.3): spread around the mid,
 * inventory skew and the max-inventory stop. They call {@link QuotePricer}, the code the bot quotes with.
 */
class MarketMakerPricingTest {

    private static final BigDecimal MID = new BigDecimal("100.00");

    @Test
    @DisplayName("Symmetric spread around the mid when inventory is exactly half of max")
    void symmetricSpread() {
        QuotePricer.Quote q = QuotePricer.price(MID, 100, 1000, 2000, 0.5);

        assertEquals(new BigDecimal("99.50"), q.bid());
        assertEquals(new BigDecimal("100.50"), q.ask());
        assertTrue(q.quoteBuy());
    }

    @Test
    @DisplayName("Holding more than half of max moves both prices down")
    void excessInventorySkewsDown() {
        QuotePricer.Quote neutral = QuotePricer.price(MID, 80, 1000, 2000, 0.5);
        QuotePricer.Quote heavy = QuotePricer.price(MID, 80, 1500, 2000, 0.5);

        assertEquals(new BigDecimal("99.60"), neutral.bid());
        assertEquals(new BigDecimal("100.40"), neutral.ask());
        assertTrue(heavy.bid().compareTo(neutral.bid()) < 0);
        assertTrue(heavy.ask().compareTo(neutral.ask()) < 0);
    }

    @Test
    @DisplayName("Holding less than half of max moves both prices up")
    void lowInventorySkewsUp() {
        QuotePricer.Quote neutral = QuotePricer.price(MID, 80, 1000, 2000, 0.5);
        QuotePricer.Quote light = QuotePricer.price(MID, 80, 0, 2000, 0.5);

        assertTrue(light.bid().compareTo(neutral.bid()) > 0);
        assertTrue(light.ask().compareTo(neutral.ask()) > 0);
    }

    @Test
    @DisplayName("Skew is capped: far above max shifts no more than at max")
    void skewIsCapped() {
        QuotePricer.Quote atMax = QuotePricer.price(MID, 80, 2000, 2000, 0.5);
        QuotePricer.Quote farAbove = QuotePricer.price(MID, 80, 50_000, 2000, 0.5);

        assertEquals(atMax.bid(), farAbove.bid());
        assertEquals(atMax.ask(), farAbove.ask());
    }

    @Test
    @DisplayName("At or above max inventory the BUY side is not quoted")
    void maxInventorySuppressesBuy() {
        assertFalse(QuotePricer.price(MID, 80, 2000, 2000, 0.5).quoteBuy());
        assertFalse(QuotePricer.price(MID, 80, 2500, 2000, 0.5).quoteBuy());
        assertTrue(QuotePricer.price(MID, 80, 1999, 2000, 0.5).quoteBuy());
    }

    @Test
    @DisplayName("Ask is always above bid, even for a tiny spread on a cheap stock")
    void askAboveBid() {
        QuotePricer.Quote q = QuotePricer.price(new BigDecimal("0.05"), 1, 1000, 2000, 0.5);

        assertTrue(q.ask().compareTo(q.bid()) > 0);
        assertTrue(q.bid().signum() > 0);
    }
}
