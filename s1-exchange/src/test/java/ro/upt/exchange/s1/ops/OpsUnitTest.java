package ro.upt.exchange.s1.ops;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.web.server.ResponseStatusException;
import ro.upt.exchange.s1.config.ExchangeTopics;
import ro.upt.exchange.s1.domain.*;
import ro.upt.exchange.s1.events.EventTypes;
import ro.upt.exchange.s1.platform.AuthenticatedUser;
import ro.upt.exchange.s1.platform.EventOutbox;
import ro.upt.exchange.s1.realtime.LivePublisher;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OpsUnitTest {

    private static final ExchangeTopics TOPICS = new ExchangeTopics(
            3, (short) 1,
            "exchange.order-commands", "exchange.orders", "exchange.trades",
            "exchange.prices", "exchange.incidents", "exchange.bots");

    private static final AuthenticatedUser ADMIN = new AuthenticatedUser(1L, 1L, "admin", Role.ADMIN);
    private static final AuthenticatedUser TRADER = new AuthenticatedUser(2L, 2L, "trader", Role.TRADER);

    @Test
    void incidentControllerAppliesBothStatusAndTypeFilters() {
        IncidentRepository repo = mock(IncidentRepository.class);
        StockRepository stocks = mock(StockRepository.class);
        EventOutbox outbox = mock(EventOutbox.class);
        IncidentController ctrl = new IncidentController(repo, stocks, outbox, TOPICS);

        Incident inc = new Incident(IncidentType.PRICE_SPIKE, IncidentSeverity.HIGH, 10L, null, null, "spike", Map.of());
        inc.setId(5L);
        Stock stock = new Stock(1L, "ACME", new BigDecimal("100.00"), 1_000_000L);
        stock.setId(10L);

        when(repo.findByStatusAndTypeOrderByCreatedAtDesc(eq(IncidentStatus.OPEN), eq(IncidentType.PRICE_SPIKE), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(inc)));
        when(stocks.findAll()).thenReturn(List.of(stock));

        Page<IncidentDto> page = ctrl.listIncidents(IncidentStatus.OPEN, IncidentType.PRICE_SPIKE, 0, 20, ADMIN);
        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().getFirst().symbol()).isEqualTo("ACME");
        verify(repo).findByStatusAndTypeOrderByCreatedAtDesc(eq(IncidentStatus.OPEN), eq(IncidentType.PRICE_SPIKE), any(Pageable.class));

        assertThatThrownBy(() -> ctrl.listIncidents(null, null, 0, 20, TRADER))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403");
    }

    @Test
    void incidentControllerClearsResolvedAtWhenReopened() {
        IncidentRepository repo = mock(IncidentRepository.class);
        StockRepository stocks = mock(StockRepository.class);
        EventOutbox outbox = mock(EventOutbox.class);
        IncidentController ctrl = new IncidentController(repo, stocks, outbox, TOPICS);

        Incident inc = new Incident(IncidentType.PRICE_SPIKE, IncidentSeverity.HIGH, null, null, null, "spike", Map.of());
        inc.setId(5L);
        when(repo.findById(5L)).thenReturn(Optional.of(inc));

        IncidentDto resolved = ctrl.updateIncidentStatus(5L, new UpdateIncidentStatusRequest(IncidentStatus.RESOLVED), ADMIN);
        assertThat(resolved.resolvedAt()).isNotNull();

        IncidentDto reopened = ctrl.updateIncidentStatus(5L, new UpdateIncidentStatusRequest(IncidentStatus.OPEN), ADMIN);
        assertThat(reopened.resolvedAt()).isNull();
        verify(outbox, times(2)).add(eq("exchange.incidents"), eq("global"), eq(EventTypes.INCIDENT_UPDATED), any());
    }

    @Test
    void botSettingsControllerUpdatesFlushesAndPublishesEvents() {
        BotConfigRepository configs = mock(BotConfigRepository.class);
        StockRepository stocks = mock(StockRepository.class);
        EventOutbox outbox = mock(EventOutbox.class);
        LivePublisher live = mock(LivePublisher.class);
        BotSettingsController ctrl = new BotSettingsController(configs, stocks, outbox, live, TOPICS);

        BotConfig cfg = new BotConfig(9L, 10L, 50, 20, 3000);
        cfg.setId(3L);
        Stock stock = new Stock(1L, "ACME", new BigDecimal("100.00"), 1_000_000L);
        stock.setId(10L);

        when(configs.findById(3L)).thenReturn(Optional.of(cfg));
        when(configs.saveAndFlush(cfg)).thenReturn(cfg);
        when(stocks.findById(10L)).thenReturn(Optional.of(stock));

        BotConfigDto dto = ctrl.updateConfig(3L,
                new UpdateBotConfigRequest(true, 120, 15L, 2500L, new BigDecimal("0.600"), 1500), ADMIN);

        assertThat(dto.spreadBps()).isEqualTo(120);
        assertThat(dto.quoteQty()).isEqualTo(15L);
        verify(configs).saveAndFlush(cfg);
        verify(outbox).add(eq("exchange.bots"), eq("ACME"), eq(EventTypes.BOT_CONFIG_CHANGED), any());
        verify(live).botConfigChanged(any());
    }
}
